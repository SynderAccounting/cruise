package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.SessionPrompts
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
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
 * The task's Settings tab over HTTP: `/settings` before the first start, after it, and after the project changed;
 * the phases' engine lines; `/sessions` with local, external and older runs; and a task of another project not found. On
 * Acme (web, api) and Globex (web) from [TenancyFixture]: Dev develops on Acme's web, Dan manages Globex.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class TaskSettingsApiIntegrationTest {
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

    @Autowired lateinit var sessionPrompts: SessionPrompts

    private val dev = "task-settings-dev@acme.example"
    private val dan = "task-settings-dan@globex.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "task-settings-api")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(dan), fixture.globex.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", dev, dan)
        fixture.close()
        listOf(dev, dan).forEach { users.findByEmail(it)?.let(users::delete) }
    }

    @Test
    fun `before the first start - no snapshot, every key's next value is the project's, every phase is next`() {
        val task = task("TA-1", "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW", DeliveryPhase.RESEARCH)
        setting(DeliverySettingKeys.TDD_REQUIRED, "true")

        val response = call(dev, "/api/delivery/$task/settings")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val body = response.json()
        assertThat(body.path("snapshot").isNull).isTrue()
        assertThat(body.path("versions").size()).isZero()
        val entries = body.path("entries").toList()
        assertThat(entries.map { it.path("key").asText() }).containsExactlyElementsOf(TaskScopedSettings.keys)
        assertThat(entries).allMatch { it.path("snapshot").isNull && it.path("next") == it.path("backend") }
        val tdd = entryOf(body, DeliverySettingKeys.TDD_REQUIRED)
        assertThat(tdd.path("group").asText()).isEqualTo("AGENT")
        assertThat(tdd.path("next").path("value").asText() to tdd.path("next").path("from").asText()).isEqualTo("true" to "PROJECT")
        val unset = entryOf(body, DeliverySettingKeys.FRONTEND_PATHS).path("next")
        assertThat(unset.path("value").isNull).isTrue()
        assertThat(unset.path("from").asText()).isEqualTo("DEFAULT")
        assertThat(unset.has("fallback")).isFalse()
        val prompts = body.path("prompts").toList()
        assertThat(prompts.map { it.path("key").asText() }).containsExactlyElementsOf(PromptKey.entries.map { it.name })
        assertThat(prompts).allMatch { it.path("snapshot").isNull && it.path("next").path("source").asText() == "BUILTIN" }
        assertThat(prompts[0].path("next").path("hash").asText()).isEqualTo(PromptTemplateCatalog.builtinHash(PromptKey.RESEARCH))
        val phases = body.path("phases").toList()
        assertThat(phases.map { it.path("phase").asText() }).containsExactly("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW")
        // The fixture's organization runs no local sessions: every phase is next on whichever agent takes it, no engine of this server.
        assertThat(phases).allMatch {
            it.path("state").asText() == "NEXT" &&
                it.path("runner").asText() == "EXTERNAL" &&
                it.path("engine").isNull &&
                it.path("agent").isNull
        }
    }

    @Test
    fun `after the first start - version 1, and a setting changed since shows its value at the start beside the next one`() {
        val task = task("TA-2", "PLAN,IMPLEMENT,REVIEW", DeliveryPhase.PLAN)
        setting(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, "false")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(TenantContext.run(web) { tasks.findById(task).orElseThrow() }, dev) }

        val started = call(dev, "/api/delivery/$task/settings").json()

        assertThat(started.path("snapshot").path("version").asInt()).isEqualTo(1)
        assertThat(started.path("snapshot").path("reason").asText()).isEqualTo("START")
        assertThat(started.path("snapshot").path("createdBy").asText()).isEqualTo(dev)
        assertThat(started.path("snapshot").path("createdAt").asText()).isNotBlank()
        assertThat(started.path("versions").map { it.path("version").asInt() }).containsExactly(1)
        assertThat(started.path("entries").toList()).allMatch { it.path("snapshot") == it.path("next") }

        jdbc.update("UPDATE settings SET value = 'true' WHERE key = ? AND project_id = ?", DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, web.projectId)
        val changed = entryOf(call(dev, "/api/delivery/$task/settings").json(), DeliverySettingKeys.RUN_TESTS_IN_SESSIONS)

        assertThat(changed.path("next").path("value").asText()).isEqualTo("true")
        assertThat(changed.path("backend")).isEqualTo(changed.path("next"))
        assertThat(changed.path("snapshot").path("value").asText()).isEqualTo("false")
        assertThat(changed.path("snapshot").path("from").asText()).isEqualTo("PROJECT")
    }

    @Test
    fun `phases - what the latest run ran on, what the next would, no skipped phase, BugFix only for a task with QA`() {
        val task = task("TA-3", "PLAN,IMPLEMENT,REVIEW", DeliveryPhase.REVIEW)
        run(task, ExecutionKind.PHASE, "PLAN", "local", Instant.parse("2026-11-18T10:00:00Z"), runFacts = """{"reportedModel":"claude-opus-4-1"}""")
        run(task, ExecutionKind.PHASE, "IMPLEMENT", EXTERNAL_WORKER_ID, Instant.parse("2026-11-18T11:00:00Z"), claimedBy = "impl-bot")

        val phases = call(dev, "/api/delivery/$task/settings").json().path("phases").toList()

        assertThat(phases.map { it.path("phase").asText() to it.path("state").asText() })
            .containsExactly("PLAN" to "RAN", "IMPLEMENT" to "RAN", "REVIEW" to "NEXT")
        val plan = phases[0]
        assertThat(plan.path("runner").asText()).isEqualTo("LOCAL")
        assertThat(plan.path("engine").asText() to plan.path("model").asText()).isEqualTo(EngineId.CLAUDE.id to "opus")
        assertThat(plan.path("reportedModel").asText()).isEqualTo("claude-opus-4-1")
        val implement = phases[1]
        assertThat(implement.path("runner").asText() to implement.path("agent").asText()).isEqualTo("EXTERNAL" to "impl-bot")
        assertThat(implement.path("engine").isNull).isTrue()

        organizations.save(fixture.acme.apply { qaEnabled = true })
        val withQa = task("TA-4", "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT", DeliveryPhase.IMPLEMENT)
        assertThat(call(dev, "/api/delivery/$withQa/settings").json().path("phases").map { it.path("phase").asText() })
            .containsExactly("IMPLEMENT", "REVIEW", "BugFix")
        assertThat(call(dev, "/api/delivery/$task/settings").json().path("phases").map { it.path("phase").asText() })
            .describedAs("a task without QA phases has no bug fixes")
            .doesNotContain("BugFix")
    }

    @Test
    fun `sessions - every run newest first, local and external, older runs with no version, and only the task's project sees them`() {
        val task = task("TA-5", "IMPLEMENT,REVIEW", DeliveryPhase.REVIEW)
        val older = run(task, ExecutionKind.PHASE, "IMPLEMENT", "local", Instant.parse("2026-11-01T10:00:00Z"))
        val local =
            run(
                task,
                ExecutionKind.PHASE,
                "REVIEW",
                "local",
                Instant.parse("2026-11-19T10:00:00Z"),
                settingsVersion = 1,
                runFacts = """{"drift":{"delivery.models-by-phase":{"value":"{}","from":"PROJECT"}},"sandbox":false}""",
            )
        val external =
            run(task, ExecutionKind.REVIEW_REWORK, "REVIEW", EXTERNAL_WORKER_ID, Instant.parse("2026-11-20T10:00:00Z"), settingsVersion = 1)
        TenantContext.run(web) {
            sessionPrompts.record(
                local,
                spec(
                    task,
                    mapOf(
                        "REVIEW" to TemplateUse(PromptSource.PROJECT, 4),
                        "PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null),
                    ),
                ),
            )
        }

        val response = call(dev, "/api/delivery/$task/sessions")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val runs = response.json().toList()
        assertThat(runs.map { it.path("executionId").asText() }).containsExactly(external.id.toString(), local.id.toString(), older.id.toString())
        val ext = runs[0]
        assertThat(ext.path("runner").asText() to ext.path("agent").asText()).isEqualTo("EXTERNAL" to "review-bot")
        assertThat(ext.path("promptKept").asBoolean()).isFalse()
        assertThat(ext.path("templates").size()).isZero()
        val mine = runs[1]
        assertThat(mine.path("kind").asText() to mine.path("phase").asText()).isEqualTo("PHASE" to "REVIEW")
        assertThat(mine.path("runner").asText()).isEqualTo("LOCAL")
        assertThat(mine.path("agent").isNull).isTrue()
        assertThat(mine.path("engine").asText() to mine.path("model").asText()).isEqualTo(EngineId.CLAUDE.id to "opus")
        assertThat(mine.path("authMethod").asText()).isEqualTo("SUBSCRIPTION")
        assertThat(mine.path("settingsVersion").asInt()).isEqualTo(1)
        assertThat(mine.path("drift").map { it.asText() }).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(mine.path("promptKept").asBoolean()).isTrue()
        assertThat(
            mine
                .path("templates")
                .path("REVIEW")
                .path("version")
                .asInt(),
        ).isEqualTo(4)
        assertThat(mine.path("templates").path("REVIEW").has("hash")).isFalse()
        assertThat(
            mine
                .path("templates")
                .path("PROJECT_RULES")
                .path("hash")
                .asText(),
        ).isEqualTo(PromptTemplateCatalog.builtinHash(PromptKey.PROJECT_RULES))
        val old = runs[2]
        assertThat(old.path("settingsVersion").isNull).isTrue()
        assertThat(old.path("drift").size()).isZero()
        assertThat(old.path("reportedModel").isNull).isTrue()

        assertThat(call(dan, "/api/delivery/$task/sessions", project = "web").statusCode()).isEqualTo(404)
        assertThat(call(dan, "/api/delivery/$task/settings", project = "web").statusCode()).isEqualTo(404)
        assertThat(call(dev, "/api/delivery/${UUID.randomUUID()}/settings").statusCode()).isEqualTo(404)
    }

    /** A phase assigned to an agent runs on that agent's machine: its next row names the agent, and no engine of this server. */
    @Test
    fun `a phase assigned to an agent is next on that agent, with no engine of this server`() {
        val task = task("TA-9", "PLAN,IMPLEMENT,REVIEW", DeliveryPhase.PLAN)
        // Analysis on this server although the organization's default is agents: PLAN is next on this server's engine.
        setting(DeliverySettingKeys.ANALYST_EXECUTOR, "local")
        TenantContext.run(web) { tasks.save(tasks.findById(task).orElseThrow().apply { phaseExecutors = "IMPLEMENT=external:impl-bot" }) }

        val phases = call(dev, "/api/delivery/$task/settings").json().path("phases").toList()

        val implement = phases.single { it.path("phase").asText() == "IMPLEMENT" }
        assertThat(implement.path("runner").asText() to implement.path("agent").asText()).isEqualTo("EXTERNAL" to "impl-bot")
        assertThat(implement.path("engine").isNull).isTrue()
        val plan = phases.single { it.path("phase").asText() == "PLAN" }
        assertThat(plan.path("runner").asText() to plan.path("engine").asText()).isEqualTo("LOCAL" to EngineId.CLAUDE.id)
    }

    private fun task(
        issueKey: String,
        phases: String,
        phase: DeliveryPhase,
    ): UUID =
        TenantContext.run(web) {
            tasks.save(DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = phases, phase = phase)).id!!
        }

    private fun run(
        task: UUID,
        kind: ExecutionKind,
        phaseKey: String,
        worker: String,
        startedAt: Instant,
        settingsVersion: Int? = null,
        runFacts: String? = null,
        claimedBy: String? = null,
    ): PhaseExecution {
        val local = worker == "local"
        return TenantContext.run(web) {
            executions.save(
                PhaseExecution(
                    taskId = task,
                    kind = kind,
                    issueKey = "TA",
                    repo = "core",
                    phaseKey = phaseKey,
                    workerId = worker,
                    state = ExecutionState.COMPLETED,
                    engineId = if (local) EngineId.CLAUDE.id else null,
                    model = if (local) "opus" else null,
                    authMethod = if (local) "SUBSCRIPTION" else null,
                    startedAt = startedAt,
                    claimedBy = claimedBy ?: if (local) null else "review-bot",
                    settingsVersion = settingsVersion,
                    runFacts = runFacts,
                ),
            )
        }
    }

    private fun spec(
        task: UUID,
        templates: Map<String, TemplateUse>,
    ) = ExecutionSpec(
        kind = ExecutionKind.PHASE,
        taskId = task,
        issueKey = "TA-5",
        phaseKey = "REVIEW",
        prompt = "the review prompt",
        workingDir = null,
        promptTemplates = templates,
    )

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
    }

    private fun entryOf(
        body: JsonNode,
        key: String,
    ): JsonNode = body.path("entries").first { it.path("key").asText() == key }

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                firstName = "Settings",
                lastName = "Test",
                authProvider = AuthProvider.GOOGLE,
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    private fun call(
        email: String,
        path: String,
        project: String = "web",
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("X-Cruise-Project", project)
                .GET()
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
