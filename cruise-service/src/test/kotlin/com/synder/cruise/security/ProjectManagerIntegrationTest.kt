package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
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
 * PROJECT_MANAGER and LEAD, over HTTP. Acme has web (A1) and api (A2). Bea manages Acme; Pia is PROJECT_MANAGER of web and
 * has api with no role; Lee is LEAD of web and DEVELOPER of api; Dev is DEVELOPER of web.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class ProjectManagerIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var dataSource: DataSource

    private val bea = "pm-bea@acme.example"
    private val pia = "pm-pia@acme.example"
    private val lee = "pm-lee@acme.example"
    private val dev = "pm-dev@acme.example"
    private val newcomer = "pm-newcomer@acme.example"
    private val people = listOf(bea, pia, lee, dev, newcomer)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "project-manager")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(pia), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.PROJECT_MANAGER), api to emptySet()))
        join.join(user(lee), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.LEAD), api to setOf(Roles.DEVELOPER)))
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (${people.joinToString { "?" }})", *people.toTypedArray())
        people.forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    /** The role is read from `project_member_roles` into `/me` and into the rights of a request in that project only. */
    @Test
    fun `a project manager's role is theirs in their project, in me and in the request's rights, and nowhere else`() {
        val inWeb = me(pia, "web")
        val inApi = me(pia, "api")

        assertThat(inWeb.path("roles").map { it.asText() }).contains(Roles.PROJECT_MANAGER).doesNotContain(Roles.MANAGER, Roles.LEAD)
        assertThat(inApi.path("roles").map { it.asText() }).doesNotContain(Roles.PROJECT_MANAGER)
        val acme = inWeb.path("organizations").single()
        assertThat(acme.path("projects").associate { it.path("key").asText() to it.path("roles").map { r -> r.asText() } })
            .containsExactlyInAnyOrderEntriesOf(mapOf("web" to listOf(Roles.PROJECT_MANAGER), "api" to emptyList()))
        assertThat(call(pia, "GET", "/api/users/me/profile", project = "web").json().path("roles").map { it.asText() })
            .contains(Roles.PROJECT_MANAGER)
    }

    /** Everything a lead has in the project — phase executors, agents, prompts, chat edit mode — and none in another. */
    @Test
    fun `a project manager has everything a lead has in their project, and nothing more in another`() {
        val missingChat = UUID.randomUUID()
        for ((who, project) in listOf(lee to "web", pia to "web")) {
            assertThat(call(who, "GET", "/api/delivery/phase-executors/assignable", project = project).statusCode()).describedAs(who).isEqualTo(200)
            assertThat(call(who, "GET", "/api/delivery/agents", project = project).statusCode()).describedAs(who).isEqualTo(200)
            assertThat(call(who, "GET", "/api/prompts?level=PROJECT", project = project).statusCode()).describedAs(who).isEqualTo(200)
            val mode = call(who, "POST", "/api/chat/$missingChat/mode", """{"editMode":false}""", project)
            assertThat(mode.statusCode()).describedAs("$who: past the role gate, to a chat that is not there").isIn(400, 404)
        }
        assertThat(call(pia, "GET", "/api/delivery/agents/permissions", project = "web").json().path("allowedPhases"))
            .isEqualTo(call(lee, "GET", "/api/delivery/agents/permissions", project = "web").json().path("allowedPhases"))

        assertThat(call(pia, "GET", "/api/delivery/phase-executors/assignable", project = "api").statusCode()).isEqualTo(403)
        assertThat(call(pia, "GET", "/api/delivery/agents", project = "api").statusCode()).isEqualTo(403)
        assertThat(call(pia, "GET", "/api/prompts?level=PROJECT", project = "api").statusCode()).isEqualTo(403)
        assertThat(call(pia, "POST", "/api/chat/$missingChat/mode", """{"editMode":false}""", "api").statusCode()).isEqualTo(403)
    }

    /**
     * The project's settings page and its writes — its own keys and its overrides of the organization's
     * connections — but not the Claude subscription nor the AI engine keys, and nothing on the organization's level.
     */
    @Test
    fun `a project manager changes their project's settings, but not the organization's nor what it pays with`() {
        assertThat(call(pia, "GET", "/api/settings/view?page=PROJECT", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(pia, "GET", "/api/settings/view?page=ORG", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(pia, "GET", "/api/settings/view?page=PROJECT", project = "api").statusCode()).isEqualTo(403)
        assertThat(
            call(pia, "PUT", "/api/settings/${UUID.randomUUID()}", """{"value":"x"}""", "web").statusCode(),
        ).describedAs("the raw rows").isEqualTo(403)

        assertThat(put(DeliverySettingKeys.BASE_BRANCH, "PROJECT", "develop").statusCode()).isEqualTo(200)
        assertThat(put(IntegrationKeys.JIRA_EMAIL, "PROJECT", "pia@acme.example").statusCode()).describedAs("an override").isEqualTo(200)
        assertThat(projectRow(DeliverySettingKeys.BASE_BRANCH)).isNotNull()

        val claude = put(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "PROJECT", "sk-ant-oat01-x")
        assertThat(claude.statusCode()).isEqualTo(403)
        assertThat(claude.json().path("message").asText()).isEqualTo("Only an organization manager changes the Claude subscription")
        val engine = put(IntegrationKeys.OPENAI_API_KEY, "PROJECT", "sk-x")
        assertThat(engine.statusCode()).isEqualTo(403)
        assertThat(engine.json().path("message").asText()).isEqualTo("Only an organization manager changes the AI engine keys")
        assertThat(put(DeliverySettingKeys.BASE_BRANCH, "ORG", "main").statusCode()).describedAs("the organization's default").isEqualTo(403)
        assertThat(put(IntegrationKeys.JIRA_EMAIL, "ORG", "pia@acme.example").statusCode()).isEqualTo(403)
        val batch =
            call(
                pia,
                "PUT",
                "/api/settings/entries",
                """{"level":"PROJECT","changes":[{"key":"${DeliverySettingKeys.CHAT_MAX_TURNS}","value":"7"},""" +
                    """{"key":"${IntegrationKeys.ANTHROPIC_API_KEY}","value":"sk-ant-x"}]}""",
                "web",
            )
        assertThat(batch.statusCode()).isEqualTo(403)
        assertThat(projectRow(DeliverySettingKeys.CHAT_MAX_TURNS)).describedAs("all or nothing").isNull()
        assertThat(projectRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN)).isNull()

        assertThat(call(pia, "DELETE", "/api/settings/entries/${IntegrationKeys.JIRA_EMAIL}?level=PROJECT", project = "web").statusCode())
            .describedAs("Reset to organization")
            .isEqualTo(204)
        assertThat(call(pia, "DELETE", "/api/settings/entries/${DeliverySettingKeys.BASE_BRANCH}?level=ORG", project = "web").statusCode())
            .isEqualTo(403)
    }

    /**
     * Reset to organization deletes the project's own value, so it is a change of what the project pays with
     * when the key is the Claude subscription's or an AI engine's — its project manager may not, and the override stays;
     * the organization's manager may.
     */
    @Test
    fun `a project manager does not reset the project's own Claude or engine key to the organization's`() {
        for ((key, what) in listOf(
            IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN to "the Claude subscription",
            IntegrationKeys.OPENAI_API_KEY to "the AI engine keys",
        )) {
            val set = call(bea, "PUT", "/api/settings/entries/$key?level=PROJECT", """{"value":"sk-web"}""", "web")
            assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)

            val refused = call(pia, "DELETE", "/api/settings/entries/$key?level=PROJECT", project = "web")

            assertThat(refused.statusCode()).describedAs(key).isEqualTo(403)
            assertThat(refused.json().path("message").asText()).isEqualTo("Only an organization manager changes $what")
            assertThat(projectRow(key)).describedAs("$key: the override stays").isNotNull()
            assertThat(call(bea, "DELETE", "/api/settings/entries/$key?level=PROJECT", project = "web").statusCode()).isEqualTo(204)
            assertThat(projectRow(key)).isNull()
        }
    }

    /** A connection tested as the project uses it; as the organization has it set, the organization manager's alone. */
    @Test
    fun `a project manager tests the project's connections, not the organization's`() {
        assertThat(call(pia, "GET", "/api/integrations/health/jira", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(pia, "GET", "/api/integrations/health", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(pia, "GET", "/api/integrations/health/jira?level=ORG", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(bea, "GET", "/api/integrations/health/jira?level=ORG", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(pia, "GET", "/api/integrations/health/jira", project = "api").statusCode()).isEqualTo(403)
        assertThat(call(pia, "GET", "/api/dashboard/connections", project = "web").statusCode()).isEqualTo(200)
    }

    /**
     * A Lead has the project's settings and connections as its Project Manager has them — its own keys, its overrides of the
     * organization's connections, their tests — but not the Claude subscription nor the AI engine keys, and nothing on the
     * organization's level.
     */
    @Test
    fun `a lead changes their project's settings and connections, but not the organization's nor what it pays with`() {
        assertThat(call(lee, "GET", "/api/settings/view?page=PROJECT", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(lee, "GET", "/api/settings/view?page=ORG", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(lee, "PUT", "/api/settings/${UUID.randomUUID()}", """{"value":"x"}""", "web").statusCode())
            .describedAs("the raw rows")
            .isEqualTo(403)

        assertThat(put(DeliverySettingKeys.BASE_BRANCH, "PROJECT", "develop", lee).statusCode()).isEqualTo(200)
        assertThat(projectRow(DeliverySettingKeys.BASE_BRANCH)?.value).isEqualTo("develop")
        val connection = put(IntegrationKeys.JIRA_EMAIL, "PROJECT", "lee@acme.example", lee)
        assertThat(connection.statusCode()).describedAs("a connection's override: ${connection.body()}").isEqualTo(200)
        assertThat(projectRow(IntegrationKeys.JIRA_EMAIL)).isNotNull()
        val batch =
            call(
                lee,
                "PUT",
                "/api/settings/entries",
                """{"level":"PROJECT","changes":[{"key":"${DeliverySettingKeys.CHAT_MAX_TURNS}","value":"7"}]}""",
                "web",
            )
        assertThat(batch.statusCode()).describedAs(batch.body()).isEqualTo(204)
        assertThat(call(lee, "GET", "/api/integrations/health/jira", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(lee, "GET", "/api/integrations/health", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(lee, "DELETE", "/api/settings/entries/${IntegrationKeys.JIRA_EMAIL}?level=PROJECT", project = "web").statusCode())
            .describedAs("Reset to organization")
            .isEqualTo(204)
        assertThat(projectRow(IntegrationKeys.JIRA_EMAIL)).isNull()

        for ((key, what) in listOf(
            IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN to "the Claude subscription",
            IntegrationKeys.OPENAI_API_KEY to "the AI engine keys",
        )) {
            val refused = put(key, "PROJECT", "sk-x", lee)
            assertThat(refused.statusCode()).describedAs(key).isEqualTo(403)
            assertThat(refused.json().path("message").asText()).isEqualTo("Only an organization manager changes $what")
            assertThat(projectRow(key)).describedAs(key).isNull()
        }
        val orgDefault = put(DeliverySettingKeys.BASE_BRANCH, "ORG", "main", lee)
        assertThat(orgDefault.statusCode()).isEqualTo(403)
        assertThat(orgDefault.json().path("message").asText())
            .isEqualTo("Only a manager of the organization may change the setting '${DeliverySettingKeys.BASE_BRANCH}'")
        assertThat(put(IntegrationKeys.JIRA_EMAIL, "ORG", "lee@acme.example", lee).statusCode()).isEqualTo(403)
        assertThat(call(lee, "DELETE", "/api/settings/entries/${DeliverySettingKeys.BASE_BRANCH}?level=ORG", project = "web").statusCode())
            .isEqualTo(403)
        assertThat(call(lee, "GET", "/api/integrations/health/jira?level=ORG", project = "web").statusCode()).isEqualTo(403)
    }

    /** A Lead's say over people stops at Developer and QA: no invitations, no project lifecycle, not the organization's members. */
    @Test
    fun `a lead neither invites, nor renames or archives the project, nor reaches the organization's members`() {
        val refused =
            listOf(
                Triple("GET", "/api/project/invitations", null),
                Triple("POST", "/api/project/invitations", """{"email":"pm-someone@acme.example","roles":["DEVELOPER"]}"""),
                Triple(
                    "POST",
                    "/api/org/invitations",
                    """{"email":"pm-someone@acme.example","orgRole":"MEMBER","projects":[{"projectId":"$web","roles":["DEVELOPER"]}]}""",
                ),
                Triple("PATCH", "/api/org/projects/$web", """{"archived":true}"""),
                Triple("PATCH", "/api/org/projects/$web", """{"name":"Renamed"}"""),
                Triple("GET", "/api/org/members", null),
                Triple("PATCH", "/api/org/members/${users.findByEmail(dev)!!.id}", "{}"),
                Triple("GET", "/api/org/claude", null),
            )
        for ((method, path, body) in refused) {
            val answer = call(lee, method, path, body, "web")
            assertThat(answer.statusCode()).describedAs("$method $path: ${answer.body()}").isEqualTo(403)
            assertThat(answer.json().path("message").asText()).describedAs("$method $path").isNotBlank()
        }
        val project = projects.findById(web).orElseThrow()
        assertThat(project.archivedAt).isNull()
        assertThat(project.name).isNotEqualTo("Renamed")
    }

    /** Roles are the request's project's: Lee leads web and only develops on api, so none of api's settings are his. */
    @Test
    fun `a lead of web gets nothing of api's settings, connections or people`() {
        assertThat(call(lee, "GET", "/api/settings/view?page=PROJECT", project = "web").statusCode()).isEqualTo(200)

        assertThat(call(lee, "GET", "/api/settings/view?page=PROJECT", project = "api").statusCode()).isEqualTo(403)
        assertThat(put(DeliverySettingKeys.BASE_BRANCH, "PROJECT", "develop", lee, "api").statusCode()).isEqualTo(403)
        assertThat(settings.findAllByKey(DeliverySettingKeys.BASE_BRANCH).firstOrNull { it.projectId == api }).isNull()
        assertThat(call(lee, "DELETE", "/api/settings/entries/${IntegrationKeys.JIRA_EMAIL}?level=PROJECT", project = "api").statusCode())
            .isEqualTo(403)
        assertThat(call(lee, "GET", "/api/integrations/health/jira", project = "api").statusCode()).isEqualTo(403)
        assertThat(call(lee, "GET", "/api/project/people", project = "api").statusCode()).isEqualTo(403)
        val models = call(lee, "GET", "/api/delivery/running-tasks/reach?key=${DeliverySettingKeys.MODELS_BY_PHASE}&scope=PROJECT", project = "api")
        assertThat(models.statusCode()).isEqualTo(403)
        assertThat(models.json().path("message").asText())
            .isEqualTo(
                "Only a manager of the organization, or a Lead or Project Manager of the project, applies its AI engine and model to its running tasks",
            )
    }

    /** A developer of the project is refused its settings page, its writes and its connection tests. */
    @Test
    fun `a developer is still refused the project's settings`() {
        assertThat(call(dev, "GET", "/api/settings/view?page=PROJECT", project = "web").statusCode()).isEqualTo(403)
        assertThat(put(DeliverySettingKeys.BASE_BRANCH, "PROJECT", "develop", dev).statusCode()).isEqualTo(403)
        assertThat(
            call(
                dev,
                "PUT",
                "/api/settings/entries",
                """{"level":"PROJECT","changes":[{"key":"${DeliverySettingKeys.CHAT_MAX_TURNS}","value":"7"}]}""",
                "web",
            ).statusCode(),
        ).isEqualTo(403)
        assertThat(call(dev, "DELETE", "/api/settings/entries/${IntegrationKeys.JIRA_EMAIL}?level=PROJECT", project = "web").statusCode())
            .isEqualTo(403)
        assertThat(call(dev, "GET", "/api/integrations/health/jira", project = "web").statusCode()).isEqualTo(403)
        assertThat(projectRow(DeliverySettingKeys.BASE_BRANCH)).isNull()
        assertThat(projectRow(DeliverySettingKeys.CHAT_MAX_TURNS)).isNull()
    }

    /** The organization's own pages and actions stay its manager's. */
    @Test
    fun `every endpoint of the organization's own stays its manager's`() {
        val invitation = """{"email":"pm-someone@acme.example","orgRole":"MEMBER","projects":[{"projectId":"$web","roles":["DEVELOPER"]}]}"""
        val refused =
            listOf(
                Triple("GET", "/api/org/members", null),
                Triple("PATCH", "/api/org/members/${users.findByEmail(lee)!!.id}", "{}"),
                Triple("GET", "/api/org/invitations", null),
                Triple("POST", "/api/org/invitations", invitation),
                Triple("GET", "/api/org/projects", null),
                Triple("POST", "/api/org/projects", """{"name":"Ops","key":"ops"}"""),
                Triple("PATCH", "/api/org", """{"name":"Renamed"}"""),
                Triple("PUT", "/api/org/qa", """{"enabled":true}"""),
                Triple("GET", "/api/org/claude", null),
                Triple("GET", "/api/org/checklist", null),
                Triple("GET", "/api/org/jira/atlassian", null),
                Triple("GET", "/api/org/github-app", null),
                Triple("GET", "/api/github/webhook/status", null),
                Triple("PUT", "/api/settings/${UUID.randomUUID()}", """{"value":"x"}"""),
                Triple("GET", "/api/settings/view?page=ORG", null),
                Triple("GET", "/api/prompts?level=ORG", null),
            )
        for ((method, path, body) in refused) {
            val answer = call(pia, method, path, body, "web")
            assertThat(answer.statusCode()).describedAs("$method $path: ${answer.body()}").isEqualTo(403)
        }

        // The audit feed is the organization's, so a project manager reads their own rows only, as any member does.
        put(DeliverySettingKeys.BASE_BRANCH, "PROJECT", "develop")
        call(bea, "PUT", "/api/settings/entries/${DeliverySettingKeys.CHAT_MAX_TURNS}?level=PROJECT", """{"value":"9"}""", "web")
        val audit = call(pia, "GET", "/api/audit?username=$bea", project = "web").json()
        assertThat(audit.path("items").map { it.path("username").asText() }).isNotEmpty.containsOnly(pia)
    }

    /** The allow-lists of project roles let PROJECT_MANAGER through: the Members page, an invitation, its card and its accept. */
    @Test
    fun `the role is granted on the Members page and by an invitation, and held once accepted`() {
        val leeId = users.findByEmail(lee)!!.id
        val granted =
            call(bea, "PATCH", "/api/org/members/$leeId", """{"projects":[{"projectId":"$web","access":true,"roles":["PROJECT_MANAGER","LEAD"]}]}""")
        assertThat(granted.statusCode()).describedAs(granted.body()).isEqualTo(200)
        assertThat(me(lee, "web").path("roles").map { it.asText() }).contains(Roles.PROJECT_MANAGER, Roles.LEAD)

        users.save(user(newcomer).apply { emailVerifiedAt = Instant.now() })
        val invited =
            call(
                bea,
                "POST",
                "/api/org/invitations",
                """{"email":"$newcomer","orgRole":"MEMBER","projects":[{"projectId":"$api","roles":["PROJECT_MANAGER"]}]}""",
            )
        assertThat(invited.statusCode()).describedAs(invited.body()).isIn(200, 201)
        val card = call(newcomer, "GET", "/api/auth/me").json().path("invitations").single()
        assertThat(
            card
                .path("projects")
                .single()
                .path("roles")
                .map { it.asText() },
        ).containsExactly(Roles.PROJECT_MANAGER)

        val accepted = call(newcomer, "POST", "/api/invitations/accept", """{"invitationId":"${card.path("id").asText()}"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(me(newcomer, "api").path("roles").map { it.asText() }).contains(Roles.PROJECT_MANAGER)
    }

    private fun put(
        key: String,
        level: String,
        value: String,
        who: String = pia,
        project: String = "web",
    ) = call(who, "PUT", "/api/settings/entries/$key?level=$level", """{"value":"$value"}""", project)

    /** Web's own row of [key]; null when it has none. */
    private fun projectRow(key: String) = settings.findAllByKey(key).firstOrNull { it.projectId == web }

    private fun user(email: String): User =
        users.findByEmail(email)
            ?: users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    private fun me(
        email: String,
        project: String,
    ): JsonNode {
        val response = call(email, "GET", "/api/auth/me", project = project)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json()
    }

    /** A call of [email]'s, in [project] (its key) when one is named. */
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
