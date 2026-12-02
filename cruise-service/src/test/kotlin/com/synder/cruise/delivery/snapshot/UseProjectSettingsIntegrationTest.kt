package com.synder.cruise.delivery.snapshot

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
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
 * "Use {Project}'s settings" on the database: the project's current settings taken into a task as its next
 * version, reason USE_PROJECT, naming the keys that changed — none taken when nothing changed, one version for two presses at
 * once, and refused before the task's first start. The next session runs on the new version; a session already running
 * keeps its own. On Acme's web from [TenancyFixture]; shares SettingsLevelsIntegrationTest's application context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class UseProjectSettingsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var engineSelector: EngineSelector

    @Autowired lateinit var promptTemplateResolverService: PromptTemplateResolverService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val json = ObjectMapper()
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "use-project")
    }

    @AfterEach
    fun tearDown() {
        resolver.evict()
        fixture.close()
    }

    @Test
    fun `the project's settings now are taken as the next version, naming what changed, and the next session runs on them`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        template(PromptKey.IMPLEMENT, 1, implement("version 1"))
        val task = task("UP-1")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, "kate@acme.example") }
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", CODEX, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        resolver.evict()
        template(PromptKey.IMPLEMENT, 2, implement("version 2"))

        val taken = TenantContext.run(web) { taskSettingsSnapshotsService.useProject(task, "lena@acme.example") }

        assertThat(taken.version).isEqualTo(2)
        assertThat(taken.reason).isEqualTo(SnapshotReason.USE_PROJECT)
        assertThat(taken.createdBy).isEqualTo("lena@acme.example")
        assertThat(json.readValue(taken.changedKeys, List::class.java)).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE, "IMPLEMENT")
        assertThat(
            TenantContext.run(web) { taskSettingsSnapshotsService.valuesOf(taken) }[DeliverySettingKeys.MODELS_BY_PHASE]?.value,
        ).isEqualTo(CODEX)
        assertThat(TenantContext.run(web) { engineSelector.resolve(task.id!!, "IMPLEMENT") }.engine.id).isEqualTo(EngineId.CODEX.id)
        assertThat(TenantContext.run(web) { promptTemplateResolverService.forTask(task) }[PromptKey.IMPLEMENT].let { it.source to it.version })
            .isEqualTo(PromptSource.PROJECT to 2)
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.versions(task.id!!) }.map { it.version }).containsExactly(1, 2)
    }

    @Test
    fun `nothing changed since the current version - no new version, the current one answered`() {
        val task = task("UP-2")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }

        val taken = TenantContext.run(web) { taskSettingsSnapshotsService.useProject(task, "lena@acme.example") }

        assertThat(taken.version).isEqualTo(1)
        assertThat(taken.reason).isEqualTo(SnapshotReason.START)
        assertThat(rowsOf(task)).isEqualTo(1)
    }

    @Test
    fun `a task that has not started takes nothing - it takes the project's settings when it starts`() {
        val task = task("UP-3")

        assertThatThrownBy { TenantContext.run(web) { taskSettingsSnapshotsService.useProject(task, "lena@acme.example") } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("The task takes the project's settings when it starts")
        assertThat(rowsOf(task)).isZero()
    }

    @Test
    fun `two pressing at once write one new version, and both get it`() {
        val task = task("UP-4")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        setting(DeliverySettingKeys.TDD_REQUIRED, "false")
        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        try {
            val answers =
                (1..2).map {
                    pool.submit<Int> {
                        go.await(5, TimeUnit.SECONDS)
                        TenantContext.run(web) { taskSettingsSnapshotsService.useProject(task, "lena@acme.example").version }
                    }
                }
            go.countDown()

            assertThat(answers.map { it.get(20, TimeUnit.SECONDS) }).containsExactly(2, 2)
        } finally {
            pool.shutdownNow()
        }
        assertThat(rowsOf(task)).isEqualTo(2)
    }

    /** A session already running keeps the version it started on; the next one runs on the version taken since. */
    @Test
    fun `a run started before keeps its version and engine, and the next run gets the new ones`() {
        setting(DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val task = task("UP-5")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        val executor =
            LocalPhaseExecutor(sessionsThatStart(), executions, engineSelector, taskSettingsSnapshotsService = taskSettingsSnapshotsService)
        TenantContext.run(web) { executor.startForTask(spec(task)) }
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", CODEX, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        resolver.evict()

        TenantContext.run(web) { taskSettingsSnapshotsService.useProject(task, null) }
        TenantContext.run(web) { executor.startForTask(spec(task)) }

        assertThat(runsOf(task)).containsExactly(Triple(EngineId.CLAUDE.id, "opus", 1), Triple(EngineId.CODEX.id, "gpt-5.5", 2))
    }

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

    /** The engine, model and settings version of each of [task]'s runs, the first first. */
    private fun runsOf(task: DeliveryTask): List<Triple<String?, String?, Int?>> =
        jdbc.query(
            "SELECT engine_id, model, settings_version FROM phase_executions WHERE task_id = ? ORDER BY created_at",
            { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getObject(3) as Int?) },
            task.id,
        )

    private fun rowsOf(task: DeliveryTask): Int =
        jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task.id)!!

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

    private companion object {
        const val CLAUDE_OPUS = """{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}"""
        const val CODEX = """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}"""
    }
}
