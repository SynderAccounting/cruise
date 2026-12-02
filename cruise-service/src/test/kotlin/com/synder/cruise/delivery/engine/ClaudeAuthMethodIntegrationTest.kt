package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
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
 * A Claude credential saved where nothing would use it decides the method Claude runs by ([com.synder.cruise.delivery.engine.service.ClaudeAuthMethodService]):
 * the organization's token or API key on AI Engine API when its default names the other method and it has no credential
 * of that one, a project's own token or key in its settings whatever its organization's default. A choice whose credential
 * is there stays, and so do the other engines' methods. And the switch on AI Engine API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class ClaudeAuthMethodIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    private val boss = "claude-method-boss@acme.example"
    private val dev = "claude-method-dev@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "claude-method")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), fixture.acme.id!!, manager = true)
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        // The audit rows these requests wrote name Acme: deleting Acme would leave them with no organization.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        listOf(boss, dev).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a token set while the organization runs Claude by an API key it does not have moves it to the subscription`() {
        default("""{"anthropic":{"method":"apiKey"},"openai":{"method":"apiKey"}}""")
        own("api", """{"anthropic":{"method":"apiKey"}}""")
        set("api", "ANTHROPIC_API_KEY", "sk-ant-api03-acme-api-own-key-11aa")
        assertThat(view().path("method").asText()).isEqualTo("API_KEY")

        val replaced = call(boss, "PUT", "/api/org/claude", """{"token":"sk-ant-oat01-acme-org-token-4f2c","owner":"Alex Morgan"}""")

        assertThat(replaced.statusCode()).isEqualTo(200)
        replaced.json().let {
            assertThat(it.path("method").asText()).isEqualTo("SUBSCRIPTION")
            assertThat(methods(it)).containsExactlyInAnyOrderEntriesOf(mapOf("web" to "SUBSCRIPTION", "api" to "API_KEY"))
        }
        val organization = json.readTree(row(null))
        assertThat(organization.path(EngineId.CLAUDE.id).path("method").asText()).isEqualTo("subscription")
        assertThat(organization.path(EngineId.CODEX.id).path("method").asText()).describedAs("another engine's method").isEqualTo("apiKey")
        assertThat(row(fixture.acmeApi.projectId)).describedAs("a project's own choice").isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
    }

    @Test
    fun `an API key set while the organization runs Claude by a subscription it does not have moves it to the key`() {
        default("""{"anthropic":{"method":"subscription"}}""")

        val set = call(boss, "PUT", "/api/org/claude/api-key", """{"key":"sk-ant-api03-acme-org-key-77aa"}""")

        assertThat(set.statusCode()).isEqualTo(200)
        assertThat(set.json().path("method").asText()).isEqualTo("API_KEY")
        assertThat(methods(set.json()).values).containsOnly("API_KEY")
    }

    @Test
    fun `nothing moves while the method chosen has its credential`() {
        default("""{"anthropic":{"method":"apiKey"}}""")
        assertThat(call(boss, "PUT", "/api/org/claude/api-key", """{"key":"sk-ant-api03-acme-org-key-77aa"}""").statusCode()).isEqualTo(200)

        val replaced = call(boss, "PUT", "/api/org/claude", """{"token":"sk-ant-oat01-acme-org-token-4f2c","owner":"Alex Morgan"}""")

        assertThat(replaced.json().path("method").asText()).isEqualTo("API_KEY")
        assertThat(row(null)).isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
        assertThat(row(fixture.acmeWeb.projectId)).isNull()
    }

    /** Even beside the organization's own API key: a project's own subscription is what its runs are to use. */
    @Test
    fun `a project's own token runs the project by its subscription, whatever its organization's default`() {
        default("""{"anthropic":{"method":"apiKey"},"openai":{"method":"apiKey"}}""")
        assertThat(call(boss, "PUT", "/api/org/claude/api-key", """{"key":"sk-ant-api03-acme-org-key-77aa"}""").statusCode()).isEqualTo(200)

        val saved =
            call(
                boss,
                "PUT",
                "/api/settings/entries",
                """{"level":"PROJECT","changes":[{"key":"CLAUDE_CODE_OAUTH_TOKEN","value":"sk-ant-oat01-acme-web-token-9b31"},""" +
                    """{"key":"CLAUDE_SUBSCRIPTION_OWNER","value":"Sam Lee"}]}""",
                "web",
            )

        assertThat(saved.statusCode()).isLessThan(300)
        view().let {
            assertThat(it.path("method").asText()).describedAs("the organization's default").isEqualTo("API_KEY")
            assertThat(methods(it)).containsExactlyInAnyOrderEntriesOf(mapOf("web" to "SUBSCRIPTION", "api" to "API_KEY"))
        }
        val web = json.readTree(row(fixture.acmeWeb.projectId))
        assertThat(web.path(EngineId.CLAUDE.id).path("method").asText()).isEqualTo("subscription")
        assertThat(web.path(EngineId.CODEX.id).path("method").asText()).describedAs("the organization's other choices, kept").isEqualTo("apiKey")
    }

    @Test
    fun `a project's own choice stays while it has its credential, and follows a credential saved while it has none`() {
        default("""{"anthropic":{"method":"apiKey"}}""")
        own("web", """{"anthropic":{"method":"apiKey"}}""")
        own("api", """{"anthropic":{"method":"apiKey"}}""")
        set("web", "ANTHROPIC_API_KEY", "sk-ant-api03-acme-web-key-50c2")

        set("web", "CLAUDE_CODE_OAUTH_TOKEN", "sk-ant-oat01-acme-web-token-9b31")
        set("api", "CLAUDE_CODE_OAUTH_TOKEN", "sk-ant-oat01-acme-api-token-ab12")

        assertThat(methods(view())).containsExactlyInAnyOrderEntriesOf(mapOf("web" to "API_KEY", "api" to "SUBSCRIPTION"))
        assertThat(row(fixture.acmeWeb.projectId)).isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
        assertThat(row(null)).describedAs("the organization's default").isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
    }

    @Test
    fun `the switch on AI Engine API sets the organization's default, for its managers alone`() {
        default("""{"anthropic":{"method":"subscription"},"openai":{"method":"apiKey"}}""")
        assertThat(call(dev, "PUT", "/api/org/claude/method", """{"method":"API_KEY"}""", "web").statusCode()).isEqualTo(403)
        call(boss, "PUT", "/api/org/claude/method", """{"method":"key"}""").let {
            assertThat(it.statusCode()).isEqualTo(400)
            assertThat(it.json().path("message").asText()).contains("method is SUBSCRIPTION or API_KEY")
        }

        val switched = call(boss, "PUT", "/api/org/claude/method", """{"method":"API_KEY"}""")

        assertThat(switched.statusCode()).isEqualTo(200)
        assertThat(switched.json().path("method").asText()).isEqualTo("API_KEY")
        val organization = json.readTree(row(null))
        assertThat(organization.path(EngineId.CLAUDE.id).path("method").asText()).isEqualTo("apiKey")
        assertThat(organization.path(EngineId.CODEX.id).path("method").asText()).isEqualTo("apiKey")
    }

    /** The organization's default of `delivery.engine-auth`, as Defaults for projects saves it. */
    private fun default(value: String) {
        val body = json.writeValueAsString(mapOf("value" to value))
        assertThat(call(boss, "PUT", "/api/settings/entries/delivery.engine-auth?level=ORG", body).statusCode()).isEqualTo(200)
    }

    /** Project [project]'s own `delivery.engine-auth`, as its AI engines save it. */
    private fun own(
        project: String,
        value: String,
    ) = set(project, "delivery.engine-auth", value)

    /** Project [project]'s own row of [key], as its settings save it. */
    private fun set(
        project: String,
        key: String,
        value: String,
    ) {
        val body = json.writeValueAsString(mapOf("value" to value))
        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", body, project).statusCode()).isEqualTo(200)
    }

    /** Acme's row of `delivery.engine-auth` — its own for [projectId] null, else the project's own; null when it has none. */
    private fun row(projectId: UUID?): String? =
        jdbc
            .queryForList(
                "SELECT value FROM settings WHERE key = 'delivery.engine-auth' AND org_id = ? AND project_id IS NOT DISTINCT FROM ?",
                String::class.java,
                fixture.acme.id,
                projectId,
            ).firstOrNull()

    private fun view(): JsonNode = call(boss, "GET", "/api/org/claude").json()

    /** The method each of Acme's projects runs Claude by, by the project's key. */
    private fun methods(view: JsonNode): Map<String, String> =
        view.path("projects").associate { project ->
            project.path("key").asText() to project.path("method").asText()
        }

    private fun user(email: String): User {
        val held = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(User(email = email, firstName = "Test", lastName = "Person", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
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
