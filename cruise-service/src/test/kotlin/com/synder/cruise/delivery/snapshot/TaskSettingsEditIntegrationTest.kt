package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.LocalPhaseExecutor
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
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
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * Changing what a task keeps, for it alone, over HTTP: its own Model per phase — kept as the task's
 * (`from: TASK`), its sessions running on it — one item taken from the project, a change over a version no longer current,
 * the requests refused, who may, and what `GET /settings` says of it. On Acme (web, api) from [TenancyFixture]: Bea manages
 * Acme, Lena leads Acme's web, Dev and Otto develop on it — Dev owns the tasks.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class TaskSettingsEditIntegrationTest {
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

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var engineSelector: EngineSelector

    @Autowired lateinit var promptTemplateResolverService: PromptTemplateResolverService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    private val bea = "settings-edit-bea@acme.example"
    private val lena = "settings-edit-lena@acme.example"
    private val dev = "settings-edit-dev@acme.example"
    private val otto = "settings-edit-otto@acme.example"
    private val people get() = listOf(bea, lena, dev, otto)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "settings-edit")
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

    /** The owner's own Model per phase is kept as the task's, and its next session runs on it. */
    @Test
    fun `the owner's own engine and model are kept for the task alone, and its next session runs on them`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val task = task("SE-1")
        start(task)
        val executor =
            LocalPhaseExecutor(sessionsThatStart(), executions, engineSelector, taskSettingsSnapshotsService = taskSettingsSnapshotsService)
        TenantContext.run(web) { executor.startForTask(spec(task)) }

        val edited = call(dev, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX))

        assertThat(edited.statusCode()).describedAs(edited.body()).isEqualTo(200)
        val body = edited.json()
        assertThat(body.path("snapshot").path("version").asInt()).isEqualTo(2)
        assertThat(body.path("snapshot").path("reason").asText()).isEqualTo("EDIT")
        assertThat(body.path("snapshot").path("createdBy").asText()).isEqualTo(dev)
        assertThat(body.path("snapshot").path("changedKeys").map { it.asText() }).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        val models = entryOf(body, DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(models.path("next").path("value").asText()).isEqualTo(CODEX)
        assertThat(models.path("next").path("from").asText()).isEqualTo("TASK")
        assertThat(models.path("setForTask").asBoolean()).isTrue()
        assertThat(models.path("backend").path("value").asText()).describedAs("the project's stays as it was").isEqualTo(CLAUDE_OPUS)
        assertThat(body.path("projectDiffers").asBoolean()).describedAs("a change made for the task is not a difference").isFalse()
        assertThat(body.path("canEdit").asBoolean()).isTrue()
        assertThat(body.path("prompts").toList()).allMatch { !it.path("setForTask").asBoolean() }
        assertThat(jdbc.queryForObject("SELECT changed_keys::text FROM task_settings WHERE task_id = ? AND version = 2", String::class.java, task))
            .isEqualTo("""["${DeliverySettingKeys.MODELS_BY_PHASE}"]""")

        TenantContext.run(web) { executor.startForTask(spec(task)) }

        assertThat(runsOf(task)).containsExactly(Triple(EngineId.CLAUDE.id, "opus", 1), Triple(EngineId.CODEX.id, "gpt-5.5", 2))
        val after = call(dev, "GET", "/api/delivery/$task/settings").json()
        assertThat(after.path("versions").map { it.path("version").asInt() to it.path("sessions").asInt() })
            .containsExactly(1 to 1, 2 to 1)
        assertThat(after.path("versions")[0].path("changedKeys").size()).isZero()
        val note = auditSummaryOf(dev, "task settings edit")
        assertThat(note).isEqualTo("SE-1: v2 (changed: ${DeliverySettingKeys.MODELS_BY_PHASE})")
    }

    /** One item taken from the project as it is now — the others stay as the task keeps them. */
    @Test
    fun `one item is taken from the project, the others stay, and a task's own value is given up for the project's`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        template(PromptKey.REVIEW, 1, review("version 1"))
        val task = task("SE-2")
        start(task)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", CODEX, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        resolver.evict()
        template(PromptKey.IMPLEMENT, 2, implement("version 2"))
        template(PromptKey.REVIEW, 2, review("version 2"))

        val taken = call(dev, "PUT", "/api/delivery/$task/settings", edit(1, take = listOf("IMPLEMENT"))).json()

        assertThat(taken.path("snapshot").path("version").asInt()).isEqualTo(2)
        assertThat(taken.path("snapshot").path("changedKeys").map { it.asText() }).containsExactly("IMPLEMENT")
        assertThat(promptOf(taken, "IMPLEMENT").path("next").path("version").asInt()).isEqualTo(2)
        assertThat(promptOf(taken, "REVIEW").path("next").path("version").asInt()).isEqualTo(1)
        assertThat(entryOf(taken, DeliverySettingKeys.MODELS_BY_PHASE).path("next").path("value").asText()).isEqualTo(CLAUDE_OPUS)
        assertThat(taken.path("projectDiffers").asBoolean()).isTrue()
        val implement = TenantContext.run(web) { promptTemplateResolverService.forTask(tasks.findById(task).orElseThrow()) }[PromptKey.IMPLEMENT]
        assertThat(implement.source to implement.version).isEqualTo(PromptSource.PROJECT to 2)

        val own = call(dev, "PUT", "/api/delivery/$task/settings", edit(2, models = GEMINI)).json()
        assertThat(entryOf(own, DeliverySettingKeys.MODELS_BY_PHASE).path("next").path("from").asText()).isEqualTo("TASK")

        val reset = call(dev, "PUT", "/api/delivery/$task/settings", edit(3, take = listOf(DeliverySettingKeys.MODELS_BY_PHASE))).json()

        assertThat(reset.path("snapshot").path("version").asInt()).isEqualTo(4)
        val models = entryOf(reset, DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(models.path("next").path("value").asText() to models.path("next").path("from").asText()).isEqualTo(CODEX to "PROJECT")
        assertThat(models.path("setForTask").asBoolean()).isFalse()
        assertThat(reset.path("versions").map { it.path("reason").asText() }).containsExactly("START", "EDIT", "EDIT", "EDIT")
    }

    /** "Use {Project}'s for all" takes every item of the project's — what is set for the task included. */
    @Test
    fun `the project's settings taken whole give up what is set for the task`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val task = task("SE-8")
        start(task)
        call(dev, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX))

        val all = call(dev, "POST", "/api/delivery/$task/settings/use-project").json()

        assertThat(all.path("snapshot").path("version").asInt()).isEqualTo(3)
        assertThat(all.path("snapshot").path("reason").asText()).isEqualTo("USE_PROJECT")
        assertThat(all.path("snapshot").path("changedKeys").map { it.asText() }).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        val models = entryOf(all, DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(models.path("next").path("value").asText() to models.path("next").path("from").asText()).isEqualTo(CLAUDE_OPUS to "PROJECT")
        assertThat(models.path("setForTask").asBoolean()).isFalse()
    }

    /** Nothing differs from the current version — no new version, the current one answered. */
    @Test
    fun `a change that changes nothing writes no version`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val task = task("SE-3")
        start(task)

        val reordered = """{ "IMPLEMENT": { "model": "opus", "provider": "anthropic" } }"""
        val same = call(dev, "PUT", "/api/delivery/$task/settings", edit(1, models = reordered))
        val taken = call(dev, "PUT", "/api/delivery/$task/settings", edit(1, take = listOf("IMPLEMENT", DeliverySettingKeys.MODELS_BY_PHASE)))

        assertThat(same.statusCode()).describedAs(same.body()).isEqualTo(200)
        assertThat(
            same
                .json()
                .path("snapshot")
                .path("version")
                .asInt(),
        ).isEqualTo(1)
        assertThat(taken.statusCode()).describedAs(taken.body()).isEqualTo(200)
        assertThat(taken.json().path("versions").size()).isEqualTo(1)
        assertThat(rowsOf(task)).isEqualTo(1)
        assertThat(auditSummaryOf(dev, "task settings edit")).isEqualTo("SE-3: nothing changed — its settings stay v1")
    }

    /** A change made over a version that is no longer current, or before the first start — 409. */
    @Test
    fun `a change over a version no longer current is refused, and so is one before the task's first start`() {
        val task = task("SE-4")
        start(task)
        call(dev, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX))

        val stale = call(bea, "PUT", "/api/delivery/$task/settings", edit(1, models = GEMINI))

        assertThat(stale.statusCode()).isEqualTo(409)
        assertThat(stale.json().path("message").asText()).isEqualTo("The task's settings changed since you opened them — now v2")
        assertThat(rowsOf(task)).isEqualTo(2)
        val notStarted = call(dev, "PUT", "/api/delivery/${task("SE-5")}/settings", edit(1, models = CODEX))
        assertThat(notStarted.statusCode()).isEqualTo(409)
        assertThat(notStarted.json().path("message").asText()).isEqualTo("The task takes the project's settings when it starts")
        assertThat(call(dev, "PUT", "/api/delivery/${UUID.randomUUID()}/settings", edit(1, models = CODEX)).statusCode()).isEqualTo(404)
    }

    /** What cannot be changed is refused with what is wrong, and nothing is written. */
    @Test
    fun `a change that cannot be made is refused, saying why`() {
        val task = task("SE-6")
        start(task)

        assertThat(refusal(task, """{"modelsByPhase":"{}"}""")).contains("baseVersion is required")
        assertThat(refusal(task, """{"baseVersion":1}""")).contains("Nothing to change")
        assertThat(refusal(task, """{"baseVersion":1,"useProject":[]}""")).contains("Nothing to change")
        assertThat(refusal(task, edit(1, take = listOf(DeliverySettingKeys.TDD_REQUIRED))))
            .contains("\"${DeliverySettingKeys.TDD_REQUIRED}\" is not something a task keeps")
        assertThat(refusal(task, edit(1, models = CODEX, take = listOf(DeliverySettingKeys.MODELS_BY_PHASE)))).contains("not both")
        assertThat(refusal(task, edit(1, models = "not json"))).startsWith("modelsByPhase is not JSON")
        assertThat(refusal(task, edit(1, models = "[]"))).startsWith("modelsByPhase is not a JSON object")
        assertThat(refusal(task, edit(1, models = """{"DEPLOY":{"provider":"openai"}}"""))).contains("\"DEPLOY\" is not a phase")
        assertThat(refusal(task, edit(1, models = """{"PLAN":"openai"}"""))).contains("PLAN is not an object")
        assertThat(refusal(task, edit(1, models = """{"PLAN":{"provider":"openai","effort":"high"}}"""))).contains("PLAN names \"effort\"")
        assertThat(refusal(task, edit(1, models = """{"PLAN":{"provider":"openai","model":5}}"""))).contains("PLAN's model is not a string")
        assertThat(refusal(task, edit(1, models = """{"REVIEW":{"provider":"mistral"}}""")))
            .contains("REVIEW runs on \"mistral\", an engine this server does not have")
            .contains(EngineId.CLAUDE.id)
        assertThat(rowsOf(task)).isEqualTo(1)
    }

    /** The owner, a manager or the project's manager — nobody else, the project's lead included. */
    @Test
    fun `only the owner, a manager or the project's manager may change what a task keeps`() {
        val task = task("SE-7")
        start(task)

        val refused = call(otto, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX))

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("message").asText())
            .isEqualTo("SE-7 belongs to $dev — only its owner, a manager or the project's Project Manager can change its settings")
        assertThat(call(lena, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX)).statusCode()).isEqualTo(403)
        assertThat(call(otto, "GET", "/api/delivery/$task/settings").json().path("canEdit").asBoolean()).isFalse()
        assertThat(call(bea, "PUT", "/api/delivery/$task/settings", edit(1, models = CODEX)).statusCode()).isEqualTo(200)
        assertThat(rowsOf(task)).isEqualTo(2)
    }

    private fun refusal(
        task: UUID,
        body: String,
    ): String {
        val response = call(dev, "PUT", "/api/delivery/$task/settings", body)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(400)
        return response.json().path("message").asText()
    }

    private fun edit(
        baseVersion: Int,
        models: String? = null,
        take: List<String>? = null,
    ): String =
        json.writeValueAsString(
            listOfNotNull("baseVersion" to baseVersion, models?.let { "modelsByPhase" to it }, take?.let { "useProject" to it }).toMap(),
        )

    private fun sessionsThatStart(): AgentSessionManager {
        val sessions = mock(AgentSessionManager::class.java)
        `when`(
            sessions.startSession(
                anyUuid(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.nullable(String::class.java),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.any(),
                ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.nullable(PhaseStatus::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenReturn(true)
        return sessions
    }

    private fun spec(task: UUID) =
        ExecutionSpec(
            kind = ExecutionKind.PHASE,
            taskId = task,
            issueKey = "SE",
            phaseKey = "IMPLEMENT",
            prompt = "do the thing",
            workingDir = null,
            repo = "core",
        )

    /** The engine, model and settings version of each of [task]'s runs, the first first. */
    private fun runsOf(task: UUID): List<Triple<String?, String?, Int?>> =
        jdbc.query(
            "SELECT engine_id, model, settings_version FROM phase_executions WHERE task_id = ? ORDER BY created_at",
            { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getObject(3) as Int?) },
            task,
        )

    private fun rowsOf(task: UUID): Int = jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task)!!

    /** The summary of [username]'s latest successful [action]. */
    private fun auditSummaryOf(
        username: String,
        action: String,
    ): String =
        json
            .readTree(
                jdbc.queryForObject(
                    "SELECT details FROM audit_logs WHERE username = ? AND action = ? AND outcome = 'SUCCESS' ORDER BY \"timestamp\" DESC LIMIT 1",
                    String::class.java,
                    username,
                    action,
                ),
            ).path("summary")
            .asText()

    private fun task(issueKey: String): UUID {
        val id =
            TenantContext.run(web) {
                tasks
                    .save(
                        DeliveryTask(
                            issueKey = issueKey,
                            summary = "Refunds",
                            phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
                            phase = DeliveryPhase.IMPLEMENT,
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

    private fun implement(note: String) = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT) + "\nKeep it small ($note)."

    private fun review(note: String) = PromptTemplateCatalog.builtin(PromptKey.REVIEW) + "\nLook at the tests first ($note)."

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                firstName = "Edit",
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

    private companion object {
        const val CLAUDE_OPUS = """{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}"""
        const val CODEX = """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}"""
        const val GEMINI = """{"IMPLEMENT":{"provider":"google","model":"gemini-2.5-pro"}}"""
    }
}
