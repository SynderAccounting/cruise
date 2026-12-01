package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.service.TaskActionRefusal
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.DemoAccount
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * A demo account over HTTP. Acme's web: Dina is a demo account with no role in it, Pia a demo account who is its Product
 * Owner; Ada is the platform's administrator, in no organization.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class DemoAccountIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    private val dina = "demo-dina@acme.example"
    private val pia = "demo-pia@acme.example"
    private val ada = "demo-ada@acme.example"
    private val people = listOf(dina, pia, ada)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "demo-account")
        val join = TenancyMembers(members, projectMembers, roles)
        val web = fixture.acmeWeb.projectId!!
        join.join(user(dina, Roles.DEMO), fixture.acme.id!!, projects = mapOf(web to emptySet()))
        join.join(user(pia, Roles.DEMO), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.PRODUCT_OWNER)))
        user(ada, Roles.ADMIN)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", fixture.acme.id)
        people.forEach { jdbc.update("DELETE FROM audit_logs WHERE username = ?", it) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
    }

    @Test
    fun `a demo account reads the project's settings, prompts and agents, never the organization's settings`() {
        assertThat(call(dina, "GET", "/api/settings/view?page=PROJECT").statusCode()).isEqualTo(200)
        assertThat(call(dina, "GET", "/api/settings/view?page=ORG").statusCode()).isEqualTo(403)

        val prompts = call(dina, "GET", "/api/prompts?level=PROJECT")
        assertThat(prompts.statusCode()).describedAs(prompts.body()).isEqualTo(200)
        assertThat(prompts.json().map { it.path("canEdit").asBoolean() }).isNotEmpty.containsOnly(false)

        assertThat(call(dina, "GET", "/api/delivery/agents").statusCode()).isEqualTo(200)
        assertThat(call(dina, "GET", "/api/delivery/agents/permissions").statusCode()).isEqualTo(200)
        assertThat(call(dina, "GET", "/api/auth/me").json().path("roles").map { it.asText() }).contains(Roles.DEMO)
    }

    /** Refused before it runs, with the sentence the pages show — a Product Owner among them, whose project role reaches none of it. */
    @Test
    fun `a demo account changes no setting, nothing of its own and no organization, whatever its project roles`() {
        val web = fixture.acmeWeb.projectId!!
        val writes =
            listOf(
                Triple("PUT", "/api/settings/entries", """{"level":"PROJECT","changes":[{"key":"delivery.base-branch","value":"dev"}]}"""),
                Triple("PUT", "/api/settings/entries/delivery.base-branch?level=PROJECT", """{"value":"dev"}"""),
                Triple("DELETE", "/api/settings/entries/delivery.base-branch?level=PROJECT", null),
                Triple("PUT", "/api/prompts/RESEARCH?level=PROJECT", """{"body":"Mine"}"""),
                Triple("POST", "/api/delivery/agents", """{"name":"mallory","phases":["IMPLEMENT"]}"""),
                Triple("POST", "/api/delivery/repos/init", null),
                Triple("PUT", "/api/users/me/profile", """{"firstName":"Mallory"}"""),
                Triple("PUT", "/api/users/me/tokens/projects", """{"token":"ghp_mallory","projectIds":["$web"]}"""),
                Triple("POST", "/api/auth/sign-in-methods/github/link", null),
                Triple("DELETE", "/api/org/membership", null),
                Triple("POST", "/api/organizations", """{"name":"Mallory","project":{"name":"Web","key":"web"}}"""),
            )
        for (who in listOf(dina, pia)) {
            for ((method, path, body) in writes) {
                val answer = call(who, method, path, body)
                assertThat(answer.statusCode()).describedAs("$who $method $path: ${answer.body()}").isEqualTo(403)
                assertThat(answer.json().path("message").asText()).describedAs("$who $method $path").isEqualTo(DemoAccount.REFUSAL)
                assertThat(answer.json().path("code").asText()).describedAs("$who $method $path").isEqualTo(DemoAccountRefusal.CODE)
            }
            val account = users.findByEmail(who)!!
            assertThat(account.firstName).describedAs(who).isNull()
            assertThat(members.findByOrgIdAndUserId(fixture.acme.id!!, account.id!!)).describedAs("$who is still in Acme").isNotNull
        }
        assertThat(call(dina, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).isFalse()
    }

    /** An encoded letter spells the same locked area to Spring MVC, so the area refuses it as itself. */
    @Test
    fun `an encoded spelling of a locked area is refused as the area itself`() {
        val writes =
            listOf(
                Triple("DELETE", "/api/%6Frg/membership", null),
                Triple("PUT", "/api/users/me/%70rofile", """{"firstName":"Mallory"}"""),
                Triple("PUT", "/api/%73ettings/entries/delivery.base-branch?level=PROJECT", """{"value":"dev"}"""),
            )
        for ((method, path, body) in writes) {
            val answer = call(dina, method, path, body)
            assertThat(answer.statusCode()).describedAs("$method $path: ${answer.body()}").isEqualTo(403)
            assertThat(answer.json().path("code").asText()).describedAs("$method $path").isEqualTo(DemoAccountRefusal.CODE)
        }
        val account = users.findByEmail(dina)!!
        assertThat(account.firstName).isNull()
        assertThat(members.findByOrgIdAndUserId(fixture.acme.id!!, account.id!!)).describedAs("Dina is still in Acme").isNotNull
    }

    @Test
    fun `a demo account opens its projects and acts on tasks as its project roles allow`() {
        val web = fixture.acmeWeb.projectId!!
        assertThat(call(dina, "PUT", "/api/users/me/last-project", """{"projectId":"$web"}""").statusCode()).isEqualTo(204)

        val made = call(pia, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")
        assertThat(made.statusCode()).describedAs(made.body()).isEqualTo(201)

        val refused = call(dina, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")
        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).describedAs("no role: view only").isEqualTo(TaskActionRefusal.VIEW_ONLY)
    }

    @Test
    fun `the platform admin makes an account a demo account and takes it back, never its own or another admin's`() {
        val id = users.findByEmail(dina)!!.id
        val taken = call(ada, "PUT", "/api/admin/people/$id/demo", """{"demo":false}""", project = null)
        assertThat(taken.statusCode()).describedAs(taken.body()).isEqualTo(200)
        assertThat(taken.json().path("demo").asBoolean()).isFalse()
        assertThat(call(dina, "PUT", "/api/users/me/profile", """{"firstName":"Dina"}""").statusCode()).isNotEqualTo(403)

        val given = call(ada, "PUT", "/api/admin/people/$id/demo", """{"demo":true}""", project = null)
        assertThat(given.json().path("demo").asBoolean()).isTrue()
        assertThat(
            given
                .json()
                .path("can")
                .path("makeAdmin")
                .asBoolean(),
        ).describedAs("a demo account is never made admin").isFalse()
        assertThat(call(dina, "PUT", "/api/users/me/profile", """{"firstName":"Mallory"}""").statusCode()).isEqualTo(403)

        val own = call(ada, "PUT", "/api/admin/people/${users.findByEmail(ada)!!.id}/demo", """{"demo":true}""", project = null)
        assertThat(own.statusCode()).isEqualTo(409)
        assertThat(own.json().path("code").asText()).isEqualTo("PLATFORM_ADMIN")
    }

    private fun user(
        email: String,
        vararg extra: String,
    ): User =
        users.save(
            User(
                email = email,
                authProvider = AuthProvider.GOOGLE,
                emailVerifiedAt = Instant.now(),
                roles = (listOf(Roles.USER) + extra).map { requireNotNull(roles.findByName(it)) }.toMutableSet(),
            ),
        )

    /** A call of [email]'s, in Acme's web unless [project] is null. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = "web",
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
