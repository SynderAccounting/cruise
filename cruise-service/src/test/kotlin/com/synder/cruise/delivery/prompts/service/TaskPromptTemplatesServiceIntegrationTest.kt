package com.synder.cruise.delivery.prompts.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.LocalPhaseExecutor
import com.synder.cruise.delivery.execution.SessionPrompts
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.PhasePromptBuilder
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
 * A prompt text for one task, over HTTP: a lead's text kept as the task's own template (`source: TASK`) and
 * its next session's prompt rendered with it, the texts' versions, the project's taken back, the texts refused, the changes
 * refused, who may, what `GET /settings` says of it, a project save applied to running tasks passing it by, a text no longer
 * usable, and the texts going with their task. On Acme (web, api) from [TenancyFixture]: Bea manages Acme, Lena leads Acme's
 * web, Pia is its project manager, Dev and Otto develop on it — Dev owns the tasks.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class TaskPromptTemplatesServiceIntegrationTest {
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

    @Autowired lateinit var sessionPrompts: SessionPrompts

    @Autowired lateinit var deliveryService: DeliveryService

    private val bea = "task-prompts-bea@acme.example"
    private val lena = "task-prompts-lena@acme.example"
    private val pia = "task-prompts-pia@acme.example"
    private val dev = "task-prompts-dev@acme.example"
    private val otto = "task-prompts-otto@acme.example"
    private val people get() = listOf(bea, lena, pia, dev, otto)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "task-prompts")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(lena), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.LEAD)))
        join.join(user(pia), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.PROJECT_MANAGER)))
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(otto), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", fixture.acme.id)
        people.forEach { jdbc.update("DELETE FROM audit_logs WHERE username = ?", it) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
    }

    /** The text is kept as the task's own, and the next session is rendered with it and records it. */
    @Test
    fun `a lead's text for one task is kept as its own template, and its next session's prompt is rendered with it`() {
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val task = task("TP-1")
        val other = task("TP-2")
        start(task)
        start(other)

        val before = call(lena, "GET", "/api/delivery/$task/prompt-templates")

        assertThat(before.statusCode()).describedAs(before.body()).isEqualTo(200)
        assertThat(before.json().map { it.path("key").asText() }).containsExactlyElementsOf(PromptKey.entries.map { it.name })
        textOf(before.json(), "IMPLEMENT").let { implement ->
            assertThat(useOf(implement.path("next"))).isEqualTo("PROJECT v1")
            assertThat(implement.path("body").asText()).isEqualTo(implement("version 1"))
            assertThat(useOf(implement.path("backend"))).isEqualTo("PROJECT v1")
            assertThat(implement.path("backendBody").asText()).isEqualTo(implement("version 1"))
            assertThat(implement.path("setForTask").asBoolean()).isFalse()
        }

        val own = implement("for TP-1 only")
        val saved = call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(own.replace("\n", "\r\n") + "\r\n\r\n", 1))

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        val body = saved.json()
        assertThat(versionOf(body)).isEqualTo(2)
        assertThat(body.path("snapshot").path("reason").asText()).isEqualTo("EDIT")
        assertThat(body.path("snapshot").path("createdBy").asText()).isEqualTo(lena)
        assertThat(changedOf(body)).containsExactly("IMPLEMENT")
        val implement = promptOf(body, "IMPLEMENT")
        assertThat(useOf(implement.path("next"))).isEqualTo("TASK v1")
        assertThat(implement.path("next").has("hash")).isFalse()
        assertThat(implement.path("setForTask").asBoolean()).isTrue()
        assertThat(useOf(implement.path("backend"))).isEqualTo("PROJECT v1")
        assertThat(body.path("projectDiffers").asBoolean()).describedAs("a text set for the task is not a difference").isFalse()
        assertThat(body.path("canEditPrompts").asBoolean()).isTrue()
        val stored = jdbc.queryForList("SELECT body FROM task_prompts WHERE task_id = ? AND prompt_key = 'IMPLEMENT'", String::class.java, task)
        assertThat(stored).describedAs("kept as the Prompts pages keep a text").containsExactly(own)
        assertThat(jdbc.queryForObject("SELECT created_by FROM task_prompts WHERE task_id = ?", UUID::class.java, task))
            .isEqualTo(users.findByEmail(lena)!!.id)
        assertThat(auditSummaryOf(lena, "task prompt edit")).isEqualTo("TP-1: its IMPLEMENT prompt is the task's own text TASK v1 — settings v2")

        val after = call(lena, "GET", "/api/delivery/$task/prompt-templates").json()
        textOf(after, "IMPLEMENT").let { text ->
            assertThat(useOf(text.path("next"))).isEqualTo("TASK v1")
            assertThat(text.path("body").asText()).isEqualTo(own)
            assertThat(useOf(text.path("backend"))).isEqualTo("PROJECT v1")
            assertThat(text.path("backendBody").asText()).isEqualTo(implement("version 1"))
            assertThat(text.path("setForTask").asBoolean()).isTrue()
        }

        // The next session, as a start renders and launches it: with the templates the task keeps.
        val keeps = TenantContext.run(web) { promptTemplateResolverService.forTask(tasks.findById(task).orElseThrow()) }
        val prompt = TenantContext.run(web) { deliveryService.previewPhasePrompt(task, DeliveryPhase.IMPLEMENT, keeps) }
        assertThat(prompt).contains("Keep it small (for TP-1 only).").doesNotContain("version 1")
        val executor = LocalPhaseExecutor(sessionsThatStart(), executions, engineSelector, sessionPrompts, taskSettingsSnapshotsService)
        TenantContext.run(web) {
            executor.startForTask(spec(task, prompt, keeps.uses(PhasePromptBuilder.templateKeysOf(DeliveryPhase.IMPLEMENT))))
        }
        val run =
            jdbc.queryForMap(
                "SELECT p.prompt, p.templates::text AS templates, e.settings_version FROM session_prompts p " +
                    "JOIN phase_executions e ON e.id = p.execution_id WHERE e.task_id = ?",
                task,
            )
        assertThat(run["prompt"] as String).contains("Keep it small (for TP-1 only).")
        assertThat(json.readTree(run["templates"] as String).path("IMPLEMENT").let(::useOf)).isEqualTo("TASK v1")
        assertThat(run["settings_version"]).isEqualTo(2)

        // A task with no text of its own reads exactly its project's templates (the goldens' ones).
        val live = promptTemplateResolverService.forProject(web.projectId)
        val untouched = TenantContext.run(web) { promptTemplateResolverService.forTask(tasks.findById(other).orElseThrow()) }
        PromptKey.entries.forEach { key -> assertThat(untouched[key]).describedAs(key.name).isEqualTo(live[key]) }
    }

    /** A second text is the next version; the same text writes nothing; the project's taken back keeps the texts. */
    @Test
    fun `texts count on per task and key, the same text writes nothing, and a reset takes the project's back`() {
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val task = task("TP-3")
        start(task)

        call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("first"), 1))
        val second = call(pia, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("second"), 2))
        val same = call(bea, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("second"), 3))

        assertThat(second.statusCode()).describedAs(second.body()).isEqualTo(200)
        assertThat(useOf(promptOf(second.json(), "IMPLEMENT").path("next"))).isEqualTo("TASK v2")
        assertThat(same.statusCode()).describedAs(same.body()).isEqualTo(200)
        assertThat(versionOf(same.json())).isEqualTo(3)
        assertThat(settingsRowsOf(task)).isEqualTo(3)
        assertThat(auditSummaryOf(bea, "task prompt edit")).isEqualTo("TP-3: its IMPLEMENT prompt is that text already — its settings stay v3")

        val reset = call(lena, "DELETE", "/api/delivery/$task/prompt-templates/IMPLEMENT?baseVersion=3")

        assertThat(reset.statusCode()).describedAs(reset.body()).isEqualTo(200)
        assertThat(versionOf(reset.json())).isEqualTo(4)
        assertThat(changedOf(reset.json())).containsExactly("IMPLEMENT")
        assertThat(useOf(promptOf(reset.json(), "IMPLEMENT").path("next"))).isEqualTo("PROJECT v1")
        assertThat(promptOf(reset.json(), "IMPLEMENT").path("setForTask").asBoolean()).isFalse()
        assertThat(auditSummaryOf(lena, "task prompt reset"))
            .isEqualTo("TP-3: its IMPLEMENT prompt is its project's again (PROJECT v1) — settings v4")
        assertThat(textRowsOf(task)).describedAs("the task's texts stay").isEqualTo(2)

        val again = call(lena, "DELETE", "/api/delivery/$task/prompt-templates/IMPLEMENT?baseVersion=4")
        assertThat(versionOf(again.json())).isEqualTo(4)
        assertThat(auditSummaryOf(lena, "task prompt reset")).isEqualTo("TP-3: its IMPLEMENT prompt is its project's already — its settings stay v4")

        val third = call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("first"), 4)).json()
        assertThat(useOf(promptOf(third, "IMPLEMENT").path("next"))).describedAs("versions count on").isEqualTo("TASK v3")
        assertThat(third.path("versions").map { it.path("reason").asText() }).containsExactly("START", "EDIT", "EDIT", "EDIT", "EDIT")
    }

    /** Checked exactly as the project's editor checks a text — 400 PROMPT_INVALID with every reason. */
    @Test
    fun `a text that cannot be used is refused with every reason, and nothing is written`() {
        val task = task("TP-4")
        start(task)

        val invalid = call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text("Do it {{ SUMMARY }}.", 1))

        assertThat(invalid.statusCode()).describedAs(invalid.body()).isEqualTo(400)
        assertThat(invalid.json().path("code").asText()).isEqualTo("PROMPT_INVALID")
        assertThat(invalid.json().path("problems").map { it.asText() })
            .isNotEmpty()
            .containsExactlyElementsOf(PromptTemplateRenderer.problems(PromptKey.IMPLEMENT, "Do it {{ SUMMARY }}."))
        val empty = call(lena, "PUT", "/api/delivery/$task/prompt-templates/PLAN", text("  \n", 1))
        assertThat(empty.json().path("problems").map { it.asText() }).containsExactly("The prompt is empty.")
        val noBase = call(lena, "PUT", "/api/delivery/$task/prompt-templates/PLAN", """{"body":"x"}""")
        assertThat(noBase.statusCode()).isEqualTo(400)
        assertThat(noBase.json().path("message").asText()).contains("baseVersion is required")
        assertThat(call(lena, "DELETE", "/api/delivery/$task/prompt-templates/PLAN").statusCode()).isEqualTo(400)
        assertThat(call(lena, "PUT", "/api/delivery/$task/prompt-templates/DEPLOY", text(implement("x"), 1)).statusCode()).isEqualTo(400)
        assertThat(textRowsOf(task)).isZero()
        assertThat(settingsRowsOf(task)).isEqualTo(1)
    }

    /** A write over a version no longer current, or before the first start — 409. */
    @Test
    fun `a write over a version no longer current is refused, and so is one before the task's first start`() {
        template(PromptKey.REVIEW, 1, review("version 1"))
        val task = task("TP-5")
        start(task)
        call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("first"), 1))

        val stale = call(bea, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("second"), 1))
        val staleReset = call(bea, "DELETE", "/api/delivery/$task/prompt-templates/IMPLEMENT?baseVersion=1")

        assertThat(stale.statusCode()).isEqualTo(409)
        assertThat(stale.json().path("message").asText()).isEqualTo("The task's settings changed since you opened them — now v2")
        assertThat(staleReset.statusCode()).isEqualTo(409)
        assertThat(textRowsOf(task)).isEqualTo(1)
        val notStarted = task("TP-6")
        val refused = call(lena, "PUT", "/api/delivery/$notStarted/prompt-templates/IMPLEMENT", text(implement("first"), 1))
        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText()).isEqualTo("The task takes the project's settings when it starts")
        assertThat(call(lena, "DELETE", "/api/delivery/$notStarted/prompt-templates/IMPLEMENT?baseVersion=1").statusCode()).isEqualTo(409)
        assertThat(textRowsOf(notStarted)).isZero()
        val unstarted = call(lena, "GET", "/api/delivery/$notStarted/prompt-templates").json()
        val review = textOf(unstarted, "REVIEW")
        assertThat(review.path("next")).describedAs("nothing kept yet: the project's").isEqualTo(review.path("backend"))
        assertThat(useOf(review.path("next"))).isEqualTo("PROJECT v1")
        assertThat(call(lena, "GET", "/api/delivery/${UUID.randomUUID()}/prompt-templates").statusCode()).isEqualTo(404)
    }

    /**
     * The project's prompt editors write a task's texts;
     * they and the task's owner — whose GitHub token the session runs the text under — read them, and the owner takes the
     * project's back through the task's settings. A change is a line in the task's log.
     */
    @Test
    fun `the project's prompt editors write a task's texts, its owner reads them too and resets one through its settings`() {
        val task = task("TP-7")
        start(task)

        for (who in listOf(dev, otto)) {
            val put = call(who, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("mine"), 1))
            assertThat(put.statusCode()).describedAs(who).isEqualTo(403)
            assertThat(put.json().path("message").asText())
                .isEqualTo("Only a manager of the organization, or a Lead or Project Manager of the project, writes a task's own prompts")
            val delete = call(who, "DELETE", "/api/delivery/$task/prompt-templates/IMPLEMENT?baseVersion=1")
            assertThat(delete.statusCode()).describedAs(who).isEqualTo(403)
        }
        assertThat(textRowsOf(task)).isZero()
        assertThat(call(dev, "GET", "/api/delivery/$task/prompt-templates").statusCode()).describedAs("the owner").isEqualTo(200)
        val stranger = call(otto, "GET", "/api/delivery/$task/prompt-templates")
        assertThat(stranger.statusCode()).isEqualTo(403)
        assertThat(stranger.json().path("message").asText())
            .isEqualTo("Only the task's owner, a manager of the organization, or a Lead or Project Manager of the project reads a task's prompts")
        call(dev, "GET", "/api/delivery/$task/settings").json().let { settings ->
            assertThat(settings.path("canEditPrompts").asBoolean()).isFalse()
            assertThat(settings.path("canReadPrompts").asBoolean()).isTrue()
        }
        assertThat(call(otto, "GET", "/api/delivery/$task/settings").json().path("canReadPrompts").asBoolean()).isFalse()
        call(lena, "GET", "/api/delivery/$task/settings").json().let { settings ->
            assertThat(settings.path("canEditPrompts").asBoolean()).isTrue()
            assertThat(settings.path("canEdit").asBoolean()).describedAs("a lead does not own the task").isFalse()
        }
        assertThat(call(pia, "GET", "/api/delivery/$task/prompt-templates").statusCode()).isEqualTo(200)
        assertThat(call(bea, "GET", "/api/delivery/$task/prompt-templates").statusCode()).isEqualTo(200)

        call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("the lead's"), 1))
        assertThat(logOf(task)).contains("--- PROMPT CHANGED: $lena changed this task's Implement prompt (the task's settings v2) ---")
        val reset = call(dev, "PUT", "/api/delivery/$task/settings", """{"baseVersion":2,"useProject":["IMPLEMENT"]}""")

        assertThat(reset.statusCode()).describedAs(reset.body()).isEqualTo(200)
        assertThat(promptOf(reset.json(), "IMPLEMENT").path("setForTask").asBoolean()).isFalse()
        assertThat(useOf(promptOf(reset.json(), "IMPLEMENT").path("next"))).isEqualTo("BUILTIN")
        assertThat(logOf(task)).contains("--- PROMPT CHANGED: $dev changed this task's Implement prompt (the task's settings v3) ---")
    }

    /**
     * A text set for the task is no difference from the project; a project save applied to the
     * running tasks passes it by; "Use {Project}'s for all" gives it up.
     */
    @Test
    fun `a project save applied to running tasks passes a text set for the task by, and taking the project's whole gives it up`() {
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val own = task("TP-8")
        val kept = task("TP-9")
        start(own)
        start(kept)
        call(lena, "PUT", "/api/delivery/$own/prompt-templates/IMPLEMENT", text(implement("for TP-8 only"), 1))
        template(PromptKey.IMPLEMENT, 2, implement("version 2"))

        assertThat(call(dev, "GET", "/api/delivery/$own/settings").json().path("projectDiffers").asBoolean()).isFalse()
        assertThat(call(dev, "GET", "/api/delivery/$kept/settings").json().path("projectDiffers").asBoolean()).isTrue()
        val reach = call(lena, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=PROJECT")
        assertThat(reach.statusCode()).describedAs(reach.body()).isEqualTo(200)
        assertThat(reach.json().path("differ").asInt() to reach.json().path("setForTask").asInt()).isEqualTo(2 to 1)

        val applied = call(lena, "POST", "/api/delivery/running-tasks/apply", """{"key":"IMPLEMENT","scope":"PROJECT"}""")

        assertThat(applied.statusCode()).describedAs(applied.body()).isEqualTo(200)
        assertThat(applied.json().path("applied").asInt() to applied.json().path("skipped").asInt()).isEqualTo(1 to 1)
        assertThat(useOf(promptOf(call(dev, "GET", "/api/delivery/$own/settings").json(), "IMPLEMENT").path("next"))).isEqualTo("TASK v1")
        assertThat(useOf(promptOf(call(dev, "GET", "/api/delivery/$kept/settings").json(), "IMPLEMENT").path("next"))).isEqualTo("PROJECT v2")

        val all = call(dev, "POST", "/api/delivery/$own/settings/use-project").json()

        assertThat(changedOf(all)).containsExactly("IMPLEMENT")
        assertThat(useOf(promptOf(all, "IMPLEMENT").path("next"))).isEqualTo("PROJECT v2")
        assertThat(promptOf(all, "IMPLEMENT").path("setForTask").asBoolean()).isFalse()
    }

    /** A text the release refuses gives way to the project's now; deleting the task deletes its texts. */
    @Test
    fun `a task's text no longer usable gives way to the project's now, and the task's texts go with it`() {
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val task = task("TP-10")
        jdbc.update(
            "INSERT INTO task_prompts (task_id, project_id, prompt_key, version, body) VALUES (?, ?, 'IMPLEMENT', 1, 'Implement it.')",
            task,
            web.projectId,
        )
        jdbc.update(
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts) " +
                "VALUES (?, ?, 1, 'START', '{}'::jsonb, '{\"IMPLEMENT\":{\"source\":\"TASK\",\"version\":1}}'::jsonb)",
            task,
            web.projectId,
        )

        val implement = TenantContext.run(web) { promptTemplateResolverService.forTask(tasks.findById(task).orElseThrow()) }[PromptKey.IMPLEMENT]

        assertThat(implement).isEqualTo(promptTemplateResolverService.forProject(web.projectId)[PromptKey.IMPLEMENT])
        assertThat(implement.source to implement.version).isEqualTo(PromptSource.PROJECT to 1)

        call(lena, "PUT", "/api/delivery/$task/prompt-templates/IMPLEMENT", text(implement("for TP-10"), 1))
        assertThat(textRowsOf(task)).isEqualTo(2)

        TenantContext.run(web) { tasks.deleteById(task) }

        assertThat(textRowsOf(task)).isZero()
        assertThat(settingsRowsOf(task)).isZero()
    }

    private fun text(
        body: String,
        baseVersion: Int,
    ): String = json.writeValueAsString(mapOf("body" to body, "baseVersion" to baseVersion))

    /** A template as JSON names it: `TASK v1`, `PROJECT v2`, `BUILTIN`. */
    private fun useOf(use: JsonNode): String =
        listOfNotNull(use.path("source").asText(), use.path("version").takeIf { it.isInt }?.let { "v${it.asInt()}" }).joinToString(" ")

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

    private fun spec(
        task: UUID,
        prompt: String,
        templates: Map<String, TemplateUse>,
    ) = ExecutionSpec(
        kind = ExecutionKind.PHASE,
        taskId = task,
        issueKey = "TP",
        phaseKey = "IMPLEMENT",
        prompt = prompt,
        workingDir = null,
        repo = "core",
        promptTemplates = templates,
    )

    private fun logOf(task: UUID): String =
        jdbc.queryForObject("SELECT COALESCE(log_output, '') FROM delivery_tasks WHERE id = ?", String::class.java, task)!!

    private fun textRowsOf(task: UUID): Int = jdbc.queryForObject("SELECT count(*) FROM task_prompts WHERE task_id = ?", Int::class.java, task)!!

    private fun settingsRowsOf(task: UUID): Int = jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task)!!

    /** The settings version a response says the task is at. */
    private fun versionOf(settings: JsonNode): Int = settings.path("snapshot").path("version").asInt()

    /** The keys a response's current version changed. */
    private fun changedOf(settings: JsonNode): List<String> = settings.path("snapshot").path("changedKeys").map { it.asText() }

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
                firstName = "Prompt",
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

    private fun promptOf(
        body: JsonNode,
        key: String,
    ): JsonNode = body.path("prompts").first { it.path("key").asText() == key }

    private fun textOf(
        list: JsonNode,
        key: String,
    ): JsonNode = list.first { it.path("key").asText() == key }
}
