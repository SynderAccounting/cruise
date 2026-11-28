package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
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
 * The platform admin panel's People list over HTTP: every account across the organizations, each
 * filter, the order, the paging, and what the caller may do to each — never any of an organization's content. Ada is a
 * platform ADMIN in no organization; Bea manages Acme, Cal is a disabled, unverified member of it; Dan is in Globex and a
 * platform ADMIN; Eve is in none, with an invitation open. The context is AdminOrganizationsIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminPeopleServiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-people-ada@platform.example"
    private val bea = "admin-people-bea@acme.example"
    private val cal = "admin-people-cal@acme.example"
    private val dan = "admin-people-dan@globex.example"
    private val eve = "admin-people-eve@nowhere.example"
    private val everyone = listOf(ada, bea, cal, dan, eve)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-people")
        val join = TenancyMembers(members, projectMembers, roles)
        user(ada, "Ada", "Lovelace", Roles.ADMIN)
        join.join(user(bea, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        join.join(user(cal, null, null, enabled = false, google = false), fixture.acme.id!!)
        join.join(user(dan, "Dan", "Admin", Roles.ADMIN), fixture.globex.id!!)
        user(eve, "Eve", "Outside")
        invitations.save(
            OrgInvitation(orgId = fixture.acme.id!!, email = eve, tokenHash = "9".repeat(64), expiresAt = Instant.now().plus(Duration.ofDays(1))),
        )
        jdbc.update("UPDATE users SET last_seen_at = now() WHERE email = ?", bea)
        TenantContext.run(fixture.acmeWeb) { tasks.save(DeliveryTask(issueKey = "ACM-5", summary = "The acme people secret plan")) }
        settings.save(
            SettingsEntry(key = "JIRA_TOKEN", value = "acme-people-secret", category = SettingsCategory.INTEGRATION_TOKEN, orgId = fixture.acme.id),
        )
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?, ?, ?)", *everyone.toTypedArray())
        everyone.forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `every account is listed across the organizations, platform admins first, then by address`() {
        val page = get("/api/admin/people?q=admin-people-")

        assertThat(page.path("items").map { it.path("email").asText() }).containsExactly(ada, dan, bea, cal, eve)
        assertThat(page.path("total").asLong()).isEqualTo(5)
        assertThat(page.path("page").asInt()).isZero()
        assertThat(page.path("size").asInt()).isEqualTo(50)
        assertThat(page.path("organizations").map { it.path("name").asText() }).contains("Acme", "Globex", "Seed")
        val bea = person(page, bea)
        assertThat(bea.path("name").asText()).isEqualTo("Bea Boss")
        assertThat(bea.path("provider").asText()).isEqualTo("GOOGLE")
        assertThat(bea.path("verified").asBoolean()).isTrue()
        assertThat(bea.path("organization").path("name").asText()).isEqualTo("Acme")
        assertThat(bea.path("organization").path("status").asText()).isEqualTo("ACTIVE")
        assertThat(bea.path("organization").path("manager").asBoolean()).isTrue()
        assertThat(bea.path("lastSeenAt").isNull).isFalse()
        val cal = person(page, cal)
        assertThat(cal.path("name").isNull).isTrue()
        assertThat(cal.path("provider").asText()).isEqualTo("LOCAL")
        assertThat(cal.path("verified").asBoolean()).isFalse()
        assertThat(cal.path("enabled").asBoolean()).isFalse()
        assertThat(cal.path("organization").path("manager").asBoolean()).isFalse()
        assertThat(cal.path("lastSeenAt").isNull).isTrue()
        val eve = person(page, eve)
        assertThat(eve.path("organization").isNull).isTrue()
        assertThat(eve.path("invitationPending").asBoolean()).isTrue()
        assertThat(person(page, dan).path("platformAdmin").asBoolean()).isTrue()
    }

    @Test
    fun `each filter narrows the list, and the paging pages it`() {
        fun emails(query: String) = get("/api/admin/people?q=admin-people-&$query").path("items").map { it.path("email").asText() }

        assertThat(emails("org=${fixture.acme.id}")).containsExactly(bea, cal)
        assertThat(emails("org=none")).containsExactly(ada, eve)
        assertThat(emails("admins=true")).containsExactly(ada, dan)
        assertThat(emails("disabled=true")).containsExactly(cal)
        assertThat(get("/api/admin/people?q=ADMIN-PEOPLE-BEA").path("items").map { it.path("email").asText() }).containsExactly(bea)
        assertThat(get("/api/admin/people?q=bea%20boss").path("items").map { it.path("email").asText() }).contains(bea)
        assertThat(get("/api/admin/people?q=admin_people").path("total").asLong()).describedAs("_ is matched as itself").isZero()
        val second = get("/api/admin/people?q=admin-people-&size=2&page=1")
        assertThat(second.path("items").map { it.path("email").asText() }).containsExactly(bea, cal)
        assertThat(second.path("total").asLong()).isEqualTo(5)
        assertThat(call("/api/admin/people?org=acme").statusCode()).isEqualTo(400)
    }

    @Test
    fun `what the caller may do to each account is said, with why not`() {
        val page = get("/api/admin/people?q=admin-people-")

        val self = person(page, ada)
        assertThat(self.path("self").asBoolean()).isTrue()
        assertThat(self.path("can").path("disable").asBoolean()).isFalse()
        assertThat(self.path("can").path("delete").asBoolean()).isFalse()
        assertThat(self.path("can").path("removeAdmin").asBoolean()).describedAs("Dan stays").isTrue()
        assertThat(self.path("blocked").path("disable").asText()).isEqualTo("You can't disable your own account.")
        val cal = person(page, cal)
        assertThat(cal.path("can").path("enable").asBoolean()).isTrue()
        assertThat(cal.path("can").path("disable").asBoolean()).isFalse()
        assertThat(cal.path("can").path("makeAdmin").asBoolean()).isFalse()
        assertThat(cal.path("blocked").path("makeAdmin").asText()).contains("disabled")
        assertThat(cal.path("blocked").has("disable")).isFalse()
        val bea = person(page, bea)
        assertThat(bea.path("can").path("disable").asBoolean()).describedAs("Acme's only enabled manager, Cal in it too").isFalse()
        assertThat(bea.path("blocked").path("disable").asText()).contains("only enabled manager of Acme")
        assertThat(bea.path("can").path("makeAdmin").asBoolean()).isTrue()
        val eve = person(page, eve)
        assertThat(eve.path("can").path("disable").asBoolean()).isTrue()
        assertThat(eve.path("can").path("delete").asBoolean()).isTrue()
        assertThat(eve.path("blocked").size()).isZero()
    }

    @Test
    fun `the list carries none of an organization's content`() {
        val body = call("/api/admin/people?q=admin-people-").body()

        for (secret in listOf("acme-people-secret", "ACM-5", "secret plan", "password")) {
            assertThat(body).describedAs(secret).doesNotContain(secret)
        }
    }

    private fun person(
        page: JsonNode,
        email: String,
    ): JsonNode = page.path("items").single { it.path("email").asText() == email }

    private fun get(path: String): JsonNode {
        val response = call(path)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return json.readTree(response.body())
    }

    private fun call(path: String): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(ada, users)}")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun user(
        email: String,
        firstName: String?,
        lastName: String?,
        vararg onAccount: String,
        enabled: Boolean = true,
        google: Boolean = true,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(
            User(
                email = email,
                firstName = firstName,
                lastName = lastName,
                enabled = enabled,
                authProvider = if (google) AuthProvider.GOOGLE else AuthProvider.LOCAL,
                password = if (google) null else "not-a-real-hash",
                roles = held,
            ),
        )
    }
}
