package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeSubscription
import com.synder.cruise.delivery.repository.ClaudeCreditPauseRepository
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
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Organization settings over HTTP: Profile, Claude on AI Engine API, Replace token, Resume
 * and the delivery config's banner field. Acme (slug `acme-org-settings`) has web and api, Globex web ([TenancyFixture]).
 * Bea manages Acme; Dana develops in web; Ada is a platform admin in Acme who manages nothing.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgSettingsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var audit: AuditLogRepository

    @Autowired lateinit var pauses: ClaudeCreditPauses

    @Autowired lateinit var pauseRows: ClaudeCreditPauseRepository

    @Autowired lateinit var dataSource: DataSource

    private val boss = "org-settings-boss@acme.example"
    private val dev = "org-settings-dev@acme.example"
    private val admin = "org-settings-admin@acme.example"
    private val orgToken = "sk-ant-oat01-acme-org-token-4f2c"
    private val apiToken = "sk-ant-oat01-acme-api-token-ab12"
    private val orgKey = "sk-ant-api03-acme-org-key-77aa"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-settings")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), fixture.acme.id!!, manager = true)
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(admin, Roles.ADMIN), fixture.acme.id!!)
    }

    @AfterEach
    fun tearDown() {
        // The audit rows these requests wrote name Acme: deleting Acme would leave them with no organization.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        listOf(boss, dev, admin).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `every member reads the profile, and only a manager changes its name and website`() {
        call(dev, "GET", "/api/org").json().let {
            assertThat(it.path("slug").asText()).isEqualTo("acme-org-settings")
            assertThat(it.path("status").asText()).isEqualTo("ACTIVE")
            assertThat(it.path("website").isNull).isTrue()
            assertThat(it.path("localSessions").asBoolean(true)).isFalse()
            assertThat(it.path("capabilities").path("claudeSubscription").asBoolean(false)).isTrue()
        }

        val renamed = call(boss, "PATCH", "/api/org", """{"name":"  Acme Corp ","website":"https://acme.example/home"}""")
        assertThat(renamed.statusCode()).isEqualTo(200)
        assertThat(renamed.json().path("name").asText()).isEqualTo("Acme Corp")
        assertThat(renamed.json().path("website").asText()).isEqualTo("https://acme.example/home")
        organizations.findById(fixture.acme.id!!).orElseThrow().let {
            assertThat(it.name).isEqualTo("Acme Corp")
            assertThat(it.slug).describedAs("the slug never changes").isEqualTo("acme-org-settings")
        }
        assertThat(call(boss, "PATCH", "/api/org", """{"website":""}""").json().path("website").isNull).isTrue()

        assertThat(call(boss, "PATCH", "/api/org", """{"name":"   "}""").statusCode()).isEqualTo(400)
        assertThat(call(boss, "PATCH", "/api/org", """{"website":"acme.example"}""").statusCode()).isEqualTo(400)
        assertThat(call(boss, "PATCH", "/api/org", """{"name":"${"x".repeat(201)}"}""").statusCode()).isEqualTo(400)
        val twoLines = call(boss, "PATCH", "/api/org", """{"name":"Acme\nCorp"}""")
        assertThat(twoLines.statusCode()).isEqualTo(400)
        assertThat(twoLines.json().path("message").asText()).isEqualTo("Enter the organization's name without control characters")
        assertThat(call(dev, "PATCH", "/api/org", """{"name":"Mine"}""").statusCode()).isEqualTo(403)
        assertThat(call(admin, "PATCH", "/api/org", """{"name":"Mine"}""").statusCode()).isEqualTo(403)
        assertThat(organizations.findById(fixture.acme.id!!).orElseThrow().name).isEqualTo("Acme Corp")
        assertThat(audit.findFiltered(boss, "organization", "update-organization", fixture.acme.id, PageRequest.of(0, 10)).content)
            .isNotEmpty()
    }

    @Test
    fun `Claude on AI Engine API shows the subscription and its projects, never the token, to its managers alone`() {
        replace(orgToken, "Alex Morgan")
        assertThat(call(boss, "PUT", "/api/settings/entries/CLAUDE_CODE_OAUTH_TOKEN?level=PROJECT", """{"value":"$apiToken"}""", "api").statusCode())
            .isEqualTo(200)
        assertThat(call(boss, "PUT", "/api/settings/entries/CLAUDE_SUBSCRIPTION_OWNER?level=PROJECT", """{"value":"Dana Lee"}""", "api").statusCode())
            .isEqualTo(200)

        val page = call(boss, "GET", "/api/org/claude")

        assertThat(page.statusCode()).isEqualTo(200)
        assertThat(page.body()).doesNotContain(orgToken, apiToken)
        val body = page.json()
        body.path("organization").let {
            assertThat(it.path("configured").asBoolean()).isTrue()
            assertThat(it.path("source").asText()).isEqualTo("ORG")
            assertThat(it.path("last4").asText()).isEqualTo("4f2c")
            assertThat(it.path("owner").asText()).isEqualTo("Alex Morgan")
            assertThat(it.path("pause").isNull).isTrue()
        }
        val byKey = body.path("projects").associateBy { it.path("key").asText() }
        assertThat(byKey.keys).containsExactly("web", "api")
        assertThat(byKey.getValue("web").let { it.path("source").asText() to it.path("last4").asText() }).isEqualTo("ORG" to "4f2c")
        assertThat(byKey.getValue("api").let { it.path("source").asText() to it.path("owner").asText() }).isEqualTo("PROJECT" to "Dana Lee")
        assertThat(call(dev, "GET", "/api/org/claude", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(admin, "GET", "/api/org/claude").statusCode()).isEqualTo(403)
        assertThat(call(dev, "PUT", "/api/org/claude", """{"token":"t","owner":"o"}""", "web").statusCode()).isEqualTo(403)
        assertThat(call(boss, "PUT", "/api/org/claude", """{"token":" ","owner":"Alex Morgan"}""").statusCode()).isEqualTo(400)
        val written = audit.findFiltered(boss, "organization", "replace-claude-subscription", fixture.acme.id, PageRequest.of(0, 10)).content
        assertThat(written.map { it.details.orEmpty() }).isNotEmpty().noneMatch { it.contains(orgToken) }
    }

    @Test
    fun `a paused subscription is on the banner, a manager resumes it, and a new token ends it`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        replace(orgToken, "Alex Morgan")
        pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", null)

        call(boss, "GET", "/api/org/claude").json().let {
            assertThat(
                it
                    .path("organization")
                    .path("pause")
                    .path("reason")
                    .asText(),
            ).isEqualTo("Credit balance is too low")
            // Auto-resume, the seeded retry minutes: the pause ends by itself, and the tab says when.
            assertThat(
                it
                    .path("organization")
                    .path("pause")
                    .path("resumeAt")
                    .isTextual,
            ).isTrue()
            assertThat(it.path("projects").all { project -> !project.path("pause").isNull }).isTrue()
        }
        call(dev, "GET", "/api/delivery/config", project = "web").json().path("claudeSubscription").let {
            assertThat(it.path("paused").asBoolean()).isTrue()
            assertThat(it.path("missing").asBoolean(true)).isFalse()
            assertThat(it.path("owner").asText()).isEqualTo("Alex Morgan")
            assertThat(it.path("reason").asText()).isEqualTo("Credit balance is too low")
            assertThat(it.path("resumeAt").isTextual).isTrue()
        }
        assertThat(call(dev, "POST", "/api/org/claude/resume", "{}", "web").statusCode()).isEqualTo(403)

        val resumed = call(boss, "POST", "/api/org/claude/resume", "{}")
        assertThat(resumed.statusCode()).isEqualTo(200)
        assertThat(
            resumed
                .json()
                .path("organization")
                .path("pause")
                .isNull,
        ).isTrue()
        assertThat(
            call(dev, "GET", "/api/delivery/config", project = "web")
                .json()
                .path("claudeSubscription")
                .path("paused")
                .asBoolean(true),
        ).isFalse()
        val resumedBy = pauseRows.findAll().single { it.orgId == fixture.acme.id }.resumedBy
        assertThat(resumedBy).isEqualTo(users.findByEmail(boss)!!.id)

        pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", null)
        replace("sk-ant-oat01-acme-new-token-9e1d", "Alex Morgan")
        call(boss, "GET", "/api/org/claude").json().path("organization").let {
            assertThat(it.path("last4").asText()).isEqualTo("9e1d")
            assertThat(it.path("pause").isNull).isTrue()
        }
        assertThat(pauseRows.findAll().filter { it.orgId == fixture.acme.id }).allMatch { it.resumedAt != null }
    }

    /**
     * Claude API key: the tab shows the method the organization's projects use — its Defaults for projects', set
     * there — and its API key, never the key; a manager sets the key here; a paused key is on the banner with why, a resume
     * of the key ends it, and a new key ends the old one's pause.
     */
    @Test
    fun `Claude on AI Engine API shows the API key and the method its projects use, and a new key ends the old key's pause`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        replace(orgToken, "Alex Morgan")
        val auth = """{"value":"{\"anthropic\":{\"method\":\"apiKey\"}}"}"""
        assertThat(call(boss, "PUT", "/api/settings/entries/delivery.engine-auth?level=ORG", auth).statusCode()).isEqualTo(200)
        call(boss, "GET", "/api/org/claude").json().let {
            assertThat(it.path("method").asText()).isEqualTo("API_KEY")
            assertThat(it.path("apiKey").path("configured").asBoolean(true)).isFalse()
            assertThat(it.path("projects").map { project -> project.path("method").asText() to project.path("apiKeySource").asText() })
                .containsOnly("API_KEY" to "NONE")
        }
        assertThat(call(dev, "PUT", "/api/org/claude/api-key", """{"key":"sk-ant-api03-x"}""", "web").statusCode()).isEqualTo(403)
        assertThat(call(boss, "PUT", "/api/org/claude/api-key", """{"key":" "}""").statusCode()).isEqualTo(400)

        val set = call(boss, "PUT", "/api/org/claude/api-key", """{"key":"  $orgKey \n"}""")

        assertThat(set.statusCode()).isEqualTo(200)
        assertThat(set.body()).doesNotContain(orgKey)
        set.json().let {
            assertThat(it.path("apiKey").path("configured").asBoolean()).isTrue()
            assertThat(it.path("apiKey").path("last4").asText()).isEqualTo("77aa")
            assertThat(it.path("projects").map { project -> project.path("apiKeySource").asText() }).containsOnly("ORG")
        }
        pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgKey), "Invalid API key", null, kind = ClaudePauseKind.INVALID_KEY)
        call(dev, "GET", "/api/delivery/config", project = "web").json().path("claudeSubscription").let {
            assertThat(it.path("paused").asBoolean()).isTrue()
            assertThat(it.path("method").asText()).isEqualTo("API_KEY")
            assertThat(it.path("kind").asText()).isEqualTo("INVALID_KEY")
            assertThat(it.path("resumeAt").isNull).describedAs("a refused key waits for a manager").isTrue()
        }
        assertThat(
            call(boss, "GET", "/api/org/claude")
                .json()
                .path("organization")
                .path("pause")
                .isNull,
        ).describedAs("the token runs").isTrue()

        call(boss, "POST", "/api/org/claude/resume", """{"method":"key"}""").let {
            assertThat(it.statusCode()).describedAs("a method that names neither credential").isEqualTo(400)
            assertThat(it.json().path("message").asText()).contains("method is SUBSCRIPTION or API_KEY")
        }
        assertThat(pauses.openFor(fixture.acmeWeb)).describedAs("nothing resumed by a bad request").isNotNull()
        val resumed = call(boss, "POST", "/api/org/claude/resume", """{"method":"apiKey"}""")
        assertThat(
            resumed
                .json()
                .path("apiKey")
                .path("pause")
                .isNull,
        ).isTrue()
        assertThat(pauses.openFor(fixture.acmeWeb)).isNull()

        pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgKey), "Credit balance is too low", null, kind = ClaudePauseKind.CREDIT)
        call(boss, "PUT", "/api/org/claude/api-key", """{"key":"sk-ant-api03-acme-new-key-31c0"}""").json().path("apiKey").let {
            assertThat(it.path("last4").asText()).isEqualTo("31c0")
            assertThat(it.path("pause").isNull).isTrue()
        }
        assertThat(pauseRows.findAll().filter { it.orgId == fixture.acme.id }).allMatch { it.resumedAt != null }
        val written = audit.findFiltered(boss, "organization", "replace-claude-api-key", fixture.acme.id, PageRequest.of(0, 10)).content
        assertThat(written.map { it.details.orEmpty() }).isNotEmpty().noneMatch { it.contains(orgKey) }
    }

    @Test
    fun `a project's own paused token is resumed by naming the project, and only a project of this organization`() {
        replace(orgToken, "Alex Morgan")
        call(boss, "PUT", "/api/settings/entries/CLAUDE_CODE_OAUTH_TOKEN?level=PROJECT", """{"value":"$apiToken"}""", "api")
        pauses.record(fixture.acmeApi, ClaudeSubscription.fingerprintOf(apiToken), "You've hit your weekly limit", null)

        assertThat(call(boss, "POST", "/api/org/claude/resume", "{}").statusCode()).describedAs("the organization's was not paused").isEqualTo(200)
        assertThat(pauses.openFor(fixture.acmeApi)).isNotNull()
        assertThat(call(boss, "POST", "/api/org/claude/resume", """{"projectId":"${fixture.globexWeb.projectId}"}""").statusCode()).isEqualTo(404)

        val resumed = call(boss, "POST", "/api/org/claude/resume", """{"projectId":"${fixture.acmeApi.projectId}"}""")

        assertThat(resumed.statusCode()).isEqualTo(200)
        assertThat(pauses.openFor(fixture.acmeApi)).isNull()
    }

    /** Replace token, as Bea presses it. */
    private fun replace(
        token: String,
        owner: String,
    ) {
        assertThat(call(boss, "PUT", "/api/org/claude", """{"token":"$token","owner":"$owner"}""").statusCode()).isEqualTo(200)
    }

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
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
