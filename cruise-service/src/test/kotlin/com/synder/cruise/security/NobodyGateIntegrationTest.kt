package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * The nobody gate over HTTP: a signed-in person in no organization is refused 403 `NOT_A_MEMBER`
 * on every API endpoint but their own account's — the ones with no role check of their own included — before any
 * controller runs, so nothing is audited for them; signing in, their profile and tokens, and the server's version still
 * answer. A member of the seed organization is not held to it, and a member of an organization that is not active is still told who
 * they are. The context is UsersPageIntegrationTest's (a real port).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class NobodyGateIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    private val stranger = "gate-stranger@acme.example"
    private val cleo = "gate-cleo@acme.example"
    private val sam = "gate-sam@initech.example"
    private lateinit var suspended: Organization

    @BeforeEach
    fun setUp() {
        user(stranger)
        TenancyMembers(members, projectMembers, roles).join(user(cleo), SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        suspended = organizations.save(Organization(slug = "gate-initech", name = "Initech", status = OrganizationStatus.SUSPENDED))
        TenancyMembers(members, projectMembers, roles).join(user(sam), suspended.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", stranger, cleo, sam)
        listOf(stranger, cleo, sam).forEach { users.findByEmail(it)?.let(users::delete) }
        organizations.deleteById(suspended.id!!)
    }

    private fun user(email: String) =
        users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    /** A call of [email]'s, as the UI and the CLI make it: their token, no project named. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun auditRowsOf(email: String): Int =
        jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE username = ?", Int::class.java, email) ?: 0

    @Test
    fun `a person in no organization is refused every endpoint but their own account's, and nothing of it is audited`() {
        val refused =
            listOf(
                call(stranger, "GET", "/api/delivery/config"),
                call(stranger, "GET", "/api/delivery/page"),
                call(stranger, "GET", "/api/delivery/github/members"),
                call(stranger, "GET", "/api/delivery/jira/projects"),
                call(stranger, "POST", "/api/delivery/sync-sources"),
                call(stranger, "POST", "/api/delivery/create", """{"issueKey":"GATE-1"}"""),
                call(stranger, "POST", "/api/chat", """{"title":"an idea","repos":["core"]}"""),
                call(stranger, "GET", "/api/org"),
            )

        refused.forEach {
            val what = "${it.request().method()} ${it.uri().path}"
            assertThat(it.statusCode()).describedAs(what).isEqualTo(403)
            assertThat(it.json().path("code").asText()).describedAs(what).isEqualTo("NOT_A_MEMBER")
            assertThat(it.json().path("message").asText()).describedAs(what).isEqualTo("You are not a member of any organization")
        }
        assertThat(auditRowsOf(stranger)).describedAs("no endpoint ran, so nothing was audited").isZero()
    }

    @Test
    fun `a person in no organization is told who they are, and reaches their profile, their tokens and the server's version`() {
        val me = call(stranger, "GET", "/api/auth/me")
        assertThat(me.statusCode()).isEqualTo(200)
        assertThat(me.json().path("email").asText()).isEqualTo(stranger)
        assertThat(me.json().path("organization").isNull).isTrue()

        assertThat(call(stranger, "GET", "/api/users/me/profile").statusCode()).isEqualTo(200)
        assertThat(call(stranger, "GET", "/api/users/me/tokens").statusCode()).isEqualTo(200)
        assertThat(call(stranger, "GET", "/api/system/info").statusCode()).isEqualTo(200)
    }

    @Test
    fun `a member of the seed organization reaches the delivery endpoints as before`() {
        assertThat(call(cleo, "GET", "/api/delivery/config").statusCode()).isEqualTo(200)
        assertThat(call(cleo, "GET", "/api/delivery/page").statusCode()).isEqualTo(200)
        assertThat(call(cleo, "GET", "/api/org").statusCode()).isEqualTo(200)
    }

    @Test
    fun `a member of an organization that is not active is told who they are, and refused the rest as before`() {
        val me = call(sam, "GET", "/api/auth/me")
        assertThat(me.statusCode()).isEqualTo(200)
        assertThat(
            me
                .json()
                .path("organization")
                .path("status")
                .asText(),
        ).isEqualTo("SUSPENDED")

        val delivery = call(sam, "GET", "/api/delivery/config")
        assertThat(delivery.statusCode()).isEqualTo(403)
        assertThat(delivery.json().path("code").asText()).isEqualTo("ORG_NOT_ACTIVE")
    }
}
