package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtAuthenticationFilter
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.MembershipRemovalService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Close organization over HTTP, as Organization settings → Danger zone sends it: a manager of Acme closes it — everyone goes
 * from it, its projects are archived and it is closed for good — while Globex, where one of its members also is, stays as it
 * was. Refused, with nothing changed, for a member who manages nothing, a demo account, a confirmation that is not exactly the
 * name, and an organization the platform keeps open. Acme (web, api): Bea manages it, Dana develops in web; Globex (web): Dana
 * manages it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgCloseIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    private val bea = "close-bea@acme.example"
    private val dana = "close-dana@acme.example"
    private val demo = "close-demo@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = checkNotNull(fixture.acme.id)
    private val globex get() = checkNotNull(fixture.globex.id)

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-close")
        val web = checkNotNull(fixture.acmeWeb.projectId)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), acme, manager = true, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        val danaUser = user(dana)
        join.join(danaUser, acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(danaUser, globex, manager = true, projects = mapOf(checkNotNull(fixture.globexWeb.projectId) to emptySet()))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, globex)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", bea, dana, demo)
        listOf(bea, dana, demo).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a manager closes the organization - everyone goes from it, its projects are archived, another organization stays`() {
        val response = call(bea, "POST", "/api/org/close", """{"confirm":"Acme"}""", org = acme)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val answer = response.json()
        assertThat(answer.path("name").asText()).isEqualTo("Acme")
        assertThat(answer.path("members").asInt()).isEqualTo(2)
        assertThat(answer.path("archived").asInt()).isEqualTo(2)
        val closed = organizations.findById(acme).get()
        assertThat(closed.status).isEqualTo(OrganizationStatus.ARCHIVED)
        assertThat(closed.statusReason).isEqualTo(MembershipRemovalService.CLOSED_BY_MANAGER)
        assertThat(closed.statusChangedBy).isEqualTo(idOf(bea))
        assertThat(members.findByOrgId(acme)).describedAs("nobody is left in it").isEmpty()
        assertThat(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(acme)).describedAs("no live project").isEmpty()
        assertThat(members.findByOrgIdAndUserId(globex, idOf(dana))).describedAs("Dana's other organization").isNotNull()
        assertThat(organizations.findById(globex).get().status).isEqualTo(OrganizationStatus.ACTIVE)
        val audited = "SELECT count(*) FROM audit_logs WHERE username = ? AND action = 'close-organization' AND outcome = 'SUCCESS'"
        assertThat(jdbc.queryForObject(audited, Long::class.java, bea)).isEqualTo(1)

        val beaNow = call(bea, "GET", "/api/auth/me").json()
        assertThat(beaNow.path("organizations").size()).describedAs("Bea belongs nowhere now: the welcome page is hers").isZero()
        val danaNow = call(dana, "GET", "/api/auth/me").json()
        assertThat(danaNow.path("organizations").map { it.path("id").asText() }).containsExactly(globex.toString())
    }

    @Test
    fun `closing is refused with its reason, and nothing changes`() {
        fun refused(
            email: String,
            confirm: String,
            status: Int,
            code: String?,
        ) {
            // Acme named, as the page names the organization it shows: Dana manages Globex, which must never be the one closed.
            val response = call(email, "POST", "/api/org/close", json.writeValueAsString(mapOf("confirm" to confirm)), org = acme)
            assertThat(response.statusCode()).describedAs("$email '$confirm': ${response.body()}").isEqualTo(status)
            code?.let { assertThat(response.json().path("code").asText()).describedAs("$email '$confirm'").isEqualTo(it) }
            assertThat(organizations.findById(acme).get().status).describedAs("$email '$confirm'").isEqualTo(OrganizationStatus.ACTIVE)
            assertThat(members.findByOrgId(acme)).describedAs("$email '$confirm'").hasSize(if (users.findByEmail(demo) == null) 2 else 3)
        }

        for (typed in listOf("acme", " Acme", "Acme ", "")) refused(bea, typed, 400, "CONFIRMATION_MISMATCH")
        refused(dana, "Acme", 403, null)
        TenancyMembers(members, projectMembers, roles).join(user(demo, Roles.DEMO), acme, manager = true)
        refused(demo, "Acme", 403, "DEMO_ACCOUNT")
        jdbc.update("UPDATE organizations SET closes_with_last_member = false WHERE id = ?", acme)
        refused(bea, "Acme", 409, "KEPT_OPEN")
        assertThat(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(acme)).hasSize(2)
    }

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Clo", lastName = "Se", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun idOf(email: String): UUID = checkNotNull(users.findByEmail(email)?.id)

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        org: UUID? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        org?.let { request.header(JwtAuthenticationFilter.ORG_HEADER, it.toString()) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body().ifEmpty { "{}" })
}
