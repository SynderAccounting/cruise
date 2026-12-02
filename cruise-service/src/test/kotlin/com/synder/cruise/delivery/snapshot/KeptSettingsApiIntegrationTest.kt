package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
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
 * What a task keeps, over HTTP: the prompt preview's note on the template a picked task keeps, and "Use {Project}'s
 * settings" — who may press it, what it answers, what it refuses. On Acme (web, api) from [TenancyFixture]: Bea manages Acme,
 * Lena leads Acme's web, Dev and Otto develop on it — Dev owns the tasks.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class KeptSettingsApiIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    private val bea = "kept-settings-bea@acme.example"
    private val lena = "kept-settings-lena@acme.example"
    private val dev = "kept-settings-dev@acme.example"
    private val otto = "kept-settings-otto@acme.example"
    private val people get() = listOf(bea, lena, dev, otto)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "kept-settings-api")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(lena), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.LEAD)))
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(otto), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", fixture.acme.id)
        people.forEach { jdbc.update("DELETE FROM audit_logs WHERE username = ?", it) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
        resolver.evict()
    }

    /**
     * What the task keeps is its next session's — the Model per phase and the templates — beside the project's now;
     * the upcoming phases name the kept engine; and the owner may take the project's settings, which then are its next.
     */
    @Test
    fun `the Settings tab shows what the task keeps beside the project's now, and who may take the project's`() {
        setting(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val task = task("KS-20", DeliveryPhase.IMPLEMENT)
        start(task)

        val same = call(dev, "GET", "/api/delivery/$task/settings").json()

        assertThat(same.path("canUseProject").asBoolean()).isTrue()
        assertThat(same.path("projectDiffers").asBoolean()).isFalse()
        assertThat(same.path("entries").filter { it.path("kept").asBoolean() }.map { it.path("key").asText() })
            .containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(same.path("prompts").toList()).allMatch { it.path("kept").asBoolean() && it.path("next") == it.path("backend") }

        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", CODEX, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        resolver.evict()
        template(PromptKey.IMPLEMENT, 2, implement("version 2"))
        val changed = call(dev, "GET", "/api/delivery/$task/settings").json()

        assertThat(changed.path("projectDiffers").asBoolean()).isTrue()
        val models = entryOf(changed, DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(models.path("kept").asBoolean()).isTrue()
        assertThat(models.path("next").path("value").asText()).isEqualTo(CLAUDE_OPUS)
        assertThat(models.path("next")).isEqualTo(models.path("snapshot"))
        assertThat(models.path("backend").path("value").asText()).isEqualTo(CODEX)
        val implement = promptOf(changed, "IMPLEMENT")
        assertThat(implement.path("next").path("source").asText() to implement.path("next").path("version").asInt()).isEqualTo("PROJECT" to 1)
        assertThat(implement.path("backend").path("version").asInt()).isEqualTo(2)
        val next = changed.path("phases").single { it.path("phase").asText() == "IMPLEMENT" }
        assertThat(listOf(next.path("state"), next.path("runner"), next.path("engine"), next.path("model")).map { it.asText() })
            .containsExactly("NEXT", "LOCAL", EngineId.CLAUDE.id, "opus")
        assertThat(call(otto, "GET", "/api/delivery/$task/settings").json().path("canUseProject").asBoolean())
            .describedAs("not Otto's task")
            .isFalse()

        val taken = call(dev, "POST", "/api/delivery/$task/settings/use-project").json()

        assertThat(taken.path("projectDiffers").asBoolean()).isFalse()
        assertThat(entryOf(taken, DeliverySettingKeys.MODELS_BY_PHASE).path("next").path("value").asText()).isEqualTo(CODEX)
        assertThat(promptOf(taken, "IMPLEMENT").path("next").path("version").asInt()).isEqualTo(2)
        assertThat(
            taken
                .path("phases")
                .single { it.path("phase").asText() == "IMPLEMENT" }
                .path("engine")
                .asText(),
        ).isEqualTo(EngineId.CODEX.id)
    }

    @Test
    fun `a task with no snapshot keeps nothing, and has nothing to take`() {
        val task = task("KS-21")

        val body = call(dev, "GET", "/api/delivery/$task/settings").json()

        assertThat(body.path("canUseProject").asBoolean()).isFalse()
        assertThat(body.path("projectDiffers").asBoolean()).isFalse()
        assertThat(body.path("entries").toList()).allMatch { !it.path("kept").asBoolean() && it.path("next") == it.path("backend") }
        assertThat(body.path("prompts").toList()).allMatch { !it.path("kept").asBoolean() && it.path("next") == it.path("backend") }
    }

    /** The owner takes the project's settings into the task; nothing changed — no new version. */
    @Test
    fun `the task's owner takes the project's settings into it - a new version only when something changed`() {
        setting(DeliverySettingKeys.TDD_REQUIRED, "true")
        val task = task("KS-10")
        start(task)

        val unchanged = call(dev, "POST", "/api/delivery/$task/settings/use-project")

        assertThat(unchanged.statusCode()).describedAs(unchanged.body()).isEqualTo(200)
        assertThat(
            unchanged
                .json()
                .path("snapshot")
                .path("version")
                .asInt(),
        ).isEqualTo(1)
        assertThat(unchanged.json().path("versions").size()).isEqualTo(1)

        jdbc.update("UPDATE settings SET value = 'false' WHERE key = ? AND project_id = ?", DeliverySettingKeys.TDD_REQUIRED, web.projectId)
        val taken = call(dev, "POST", "/api/delivery/$task/settings/use-project")

        assertThat(taken.statusCode()).describedAs(taken.body()).isEqualTo(200)
        val body = taken.json()
        assertThat(body.path("snapshot").path("version").asInt()).isEqualTo(2)
        assertThat(body.path("snapshot").path("reason").asText()).isEqualTo("USE_PROJECT")
        assertThat(body.path("snapshot").path("createdBy").asText()).isEqualTo(dev)
        assertThat(body.path("versions").map { it.path("version").asInt() }).containsExactly(1, 2)
        assertThat(body.has("entries") && body.has("prompts") && body.has("phases")).describedAs("the body of GET /settings").isTrue()
        assertThat(jdbc.queryForObject("SELECT changed_keys::text FROM task_settings WHERE task_id = ? AND version = 2", String::class.java, task))
            .isEqualTo("""["${DeliverySettingKeys.TDD_REQUIRED}"]""")
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE username = ? AND action = 'task settings use project' AND outcome = 'SUCCESS'",
                Int::class.java,
                dev,
            ),
        ).isEqualTo(2)
    }

    /** The owner, a manager or the project's manager — nobody else; a task not started yet — 409. */
    @Test
    fun `only the owner, a manager or the project's manager may press it, and a task not started yet is refused`() {
        val task = task("KS-11")
        start(task)

        val refused = call(otto, "POST", "/api/delivery/$task/settings/use-project")

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("message").asText())
            .isEqualTo("KS-11 belongs to $dev — only its owner, a manager or the project's Project Manager can take the project's settings into it")
        assertThat(call(bea, "POST", "/api/delivery/$task/settings/use-project").statusCode()).isEqualTo(200)
        val notStarted = call(dev, "POST", "/api/delivery/${task("KS-12")}/settings/use-project")
        assertThat(notStarted.statusCode()).isEqualTo(409)
        assertThat(notStarted.json().path("message").asText()).isEqualTo("The task takes the project's settings when it starts")
        assertThat(call(dev, "POST", "/api/delivery/${UUID.randomUUID()}/settings/use-project").statusCode()).isEqualTo(404)
    }

    /** The preview renders what a task starting now gets, not the template the picked task itself keeps. */
    @Test
    fun `the prompt preview renders the project's template, not the one the picked task keeps`() {
        template(PromptKey.RESEARCH, 4, research("version 4"))
        val kept = task("KS-1")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(tasks.findById(kept).orElseThrow(), null) }
        template(PromptKey.RESEARCH, 5, research("version 5"))

        val preview = call(lena, "POST", "/api/prompts/RESEARCH/preview", """{"taskId":"$kept"}""")

        assertThat(preview.statusCode()).describedAs(preview.body()).isEqualTo(200)
        assertThat(preview.json().path("prompt").asText()).contains("version 5").doesNotContain("version 4")
    }

    private fun task(
        issueKey: String,
        phase: DeliveryPhase = DeliveryPhase.PLAN,
    ): UUID {
        val id =
            TenantContext.run(web) {
                tasks
                    .save(
                        DeliveryTask(
                            issueKey = issueKey,
                            summary = "Refunds",
                            phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
                            phase = phase,
                            operatorEmail = dev,
                        ),
                    ).id!!
            }
        jdbc.update(
            "INSERT INTO delivery_repo_targets (task_id, repo, branch, project_id) VALUES (?, 'core', ?, ?)",
            id,
            "$issueKey-AI-refunds",
            web.projectId,
        )
        return id
    }

    /** The task's first start, as far as its settings go: version 1 of its snapshot. */
    private fun start(task: UUID) {
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(tasks.findById(task).orElseThrow(), dev) }
    }

    private fun setting(
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            web.orgId,
            web.projectId,
        )
        resolver.evict()
    }

    private fun template(
        key: PromptKey,
        version: Int,
        body: String,
    ) {
        jdbc.update(
            "INSERT INTO prompt_templates (org_id, project_id, prompt_key, version, body) VALUES (?, ?, ?, ?, ?)",
            fixture.acme.id,
            web.projectId,
            key.name,
            version,
            body,
        )
    }

    private fun research(note: String) = PromptTemplateCatalog.builtin(PromptKey.RESEARCH) + "\nAsk the team first ($note)."

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                firstName = "Kept",
                lastName = "Test",
                authProvider = AuthProvider.GOOGLE,
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .header("X-Cruise-Project", "web")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun entryOf(
        body: JsonNode,
        key: String,
    ): JsonNode = body.path("entries").first { it.path("key").asText() == key }

    private fun promptOf(
        body: JsonNode,
        key: String,
    ): JsonNode = body.path("prompts").first { it.path("key").asText() == key }

    private fun implement(note: String) = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT) + "\nKeep it small ($note)."

    private companion object {
        const val CLAUDE_OPUS = """{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}"""
        const val CODEX = """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}"""
    }
}
