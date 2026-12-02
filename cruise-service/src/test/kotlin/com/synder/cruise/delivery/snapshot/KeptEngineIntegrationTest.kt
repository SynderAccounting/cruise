package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.LocalPhaseExecutor
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * A task keeps the engine and model of each phase its snapshot version recorded: the engine choice, a
 * local run's record and the start gate all read it, and a change to the project's Model per phase after the version reaches
 * only the tasks that start afterwards. A task with no snapshot runs on the project's, as before. On Acme's web from
 * [TenancyFixture]; shares SettingsLevelsIntegrationTest's application context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class KeptEngineIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var engineSelector: EngineSelector

    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "kept-engine")
    }

    @AfterEach
    fun tearDown() {
        resolver.evict()
        fixture.close()
    }

    @Test
    fun `a task runs on the engine its version keeps, and a project change after it reaches only tasks that start afterwards`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task("KE-1")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, "kate@acme.example") }
        changeModels(CODEX)
        val fresh = task("KE-2")

        val choice = TenantContext.run(web) { engineSelector.resolve(kept.id!!, "IMPLEMENT") }

        assertThat(choice.engine.id to choice.model).isEqualTo(EngineId.CLAUDE.id to "opus")
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.keptModelsByPhase(kept.id!!) }).isEqualTo(CLAUDE_OPUS)
        assertThat(TenantContext.run(web) { engineSelector.resolve(fresh.id!!, "IMPLEMENT") }.let { it.engine.id to it.model })
            .describedAs("a task with no snapshot runs on the project's")
            .isEqualTo(EngineId.CODEX.id to "gpt-5.5")
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.keptModelsByPhase(fresh.id!!) }).isNull()
        assertThat(TenantContext.run(web) { engineSelector.resolveLive("IMPLEMENT") }.engine.id).isEqualTo(EngineId.CODEX.id)
    }

    @Test
    fun `a version that recorded no Model per phase keeps every phase on Claude's default`() {
        val task = task("KE-3")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        changeModels(CODEX)

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.keptModelsByPhase(task.id!!) }).isEqualTo("{}")
        val choice = TenantContext.run(web) { engineSelector.resolve(task.id!!, "IMPLEMENT") }
        assertThat(choice.engine.id to choice.model).isEqualTo(EngineId.CLAUDE.id to null)
    }

    @Test
    fun `a version that does not hold the key leaves the task on the project's engine`() {
        val task = task("KE-4")
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CODEX)
        jdbc.update(
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts) " +
                "VALUES (?, ?, 1, 'START', '[]'::jsonb, '{}'::jsonb)",
            task.id,
            web.projectId,
        )

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.keptModelsByPhase(task.id!!) }).isNull()
        assertThat(TenantContext.run(web) { engineSelector.resolve(task.id!!, "IMPLEMENT") }.engine.id).isEqualTo(EngineId.CODEX.id)
    }

    /** The next session's record names the kept model, whatever the project switched to since. */
    @Test
    fun `a local run's record is stamped with the engine its task keeps, and a fresh task's with the project's`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task("KE-5")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        changeModels(CODEX)
        val fresh = task("KE-6")
        val starting = mock(AgentSessionManager::class.java)
        `when`(
            starting.startSession(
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
        val executor = LocalPhaseExecutor(starting, executions, engineSelector, taskSettingsSnapshotsService = taskSettingsSnapshotsService)

        TenantContext.run(web) { executor.startForTask(spec(kept)) }
        TenantContext.run(web) { executor.startForTask(spec(fresh)) }

        assertThat(recordOf(kept)).isEqualTo(Triple(EngineId.CLAUDE.id, "opus", 1))
        assertThat(recordOf(fresh)).isEqualTo(Triple(EngineId.CODEX.id, "gpt-5.5", 1))
    }

    /** The start gate asks about the engine the task keeps: Claude kept, Claude's subscription is what refuses it. */
    @Test
    fun `the start gate asks about the engine the task keeps, not the project's now`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        setting(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")
        setting(DeliverySettingKeys.PRIMARY_REPO, "core")
        setting(DeliverySettingKeys.BASE_BRANCH, "main")
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task("KE-7")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        changeModels(CODEX)
        val fresh = task("KE-8")

        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(kept) }).startsWith(ClaudeSubscriptions.REQUIRED)
        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(fresh) })
            .describedAs("Codex by its API key, the project's now")
            .isNull()
    }

    /** A refusal of the engine a task keeps says which it keeps, what the project runs now, and where to switch. */
    @Test
    fun `a refusal of the engine a task keeps names it, the project's now, and where to switch`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        setting(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")
        setting(DeliverySettingKeys.PRIMARY_REPO, "core")
        setting(DeliverySettingKeys.BASE_BRANCH, "main")
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task("KE-9")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        changeModels(CODEX)
        val refused =
            "${ClaudeSubscriptions.REQUIRED} This task keeps Claude · opus from its settings v1; Web runs Implement on Codex · gpt-5.5 " +
                "now — use Web's settings on the task's Settings tab to switch."

        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(kept) }).isEqualTo(refused)
        assertThat(TenantContext.run(web) { sessions.launchRefusal(kept.id!!, "IMPLEMENT") }).isEqualTo(refused)
        assertThatThrownBy { TenantContext.run(web) { sessions.checkLaunch(kept.id!!, "IMPLEMENT") } }.hasMessage(refused)

        changeModels(CLAUDE_OPUS)

        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(kept) })
            .describedAs("the project runs the engine the task keeps: nothing to switch to")
            .isEqualTo(ClaudeSubscriptions.REQUIRED)
    }

    /** The hint is said only where switching helps: no local sessions in the organization refuse the project's engine too. */
    @Test
    fun `a refusal that the project's engine would meet as well names no kept engine`() {
        organizations.save(fixture.acme.apply { localSessions = false })
        setting(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")
        setting(DeliverySettingKeys.PRIMARY_REPO, "core")
        setting(DeliverySettingKeys.BASE_BRANCH, "main")
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task("KE-10")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        changeModels(CODEX)

        val refusal = TenantContext.run(web) { sessions.launchRefusal(kept.id!!, "IMPLEMENT") }

        assertThat(refusal).isNotNull().doesNotContain("This task keeps")
    }

    /** A run runs on the Model per phase its task keeps — a project change to it is no drift; other keys still drift. */
    @Test
    fun `a project change to the Model per phase is no drift for a task that keeps it, and other settings still drift`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val task = task("KE-10")
        val snapshot = TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(task.id!!)!! }
        changeModels(CODEX)

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.drift(snapshot) }).isEmpty()

        setting(DeliverySettingKeys.TDD_REQUIRED, "false")

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.drift(snapshot) }.keys).containsExactly(DeliverySettingKeys.TDD_REQUIRED)
    }

    private fun task(issueKey: String): DeliveryTask =
        TenantContext.run(web) {
            tasks.save(
                DeliveryTask(
                    issueKey = issueKey,
                    summary = "Refunds",
                    phases = "IMPLEMENT,REVIEW",
                    phase = DeliveryPhase.IMPLEMENT,
                    phaseStatus = PhaseStatus.PENDING,
                ),
            )
        }

    private fun spec(task: DeliveryTask) =
        ExecutionSpec(
            kind = ExecutionKind.PHASE,
            taskId = task.id!!,
            issueKey = task.issueKey,
            phaseKey = "IMPLEMENT",
            prompt = "do the thing",
            workingDir = null,
            repo = "core",
        )

    /** The engine, model and settings version of [task]'s one run. */
    private fun recordOf(task: DeliveryTask): Triple<String?, String?, Int?> =
        jdbc.queryForObject(
            "SELECT engine_id, model, settings_version FROM phase_executions WHERE task_id = ?",
            { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getObject(3) as Int?) },
            task.id,
        )!!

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

    /** The project's Model per phase changed — as a lead saving Settings does. */
    private fun changeModels(value: String) {
        val changed =
            jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", value, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        if (changed == 0) setting(DeliverySettingKeys.MODELS_BY_PHASE, value)
        resolver.evict()
    }

    private companion object {
        const val CLAUDE_OPUS = """{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}"""
        const val CODEX = """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}"""
    }
}
