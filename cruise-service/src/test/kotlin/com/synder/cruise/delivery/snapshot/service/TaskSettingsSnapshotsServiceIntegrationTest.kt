package com.synder.cruise.delivery.snapshot.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.snapshot.SettingValue
import com.synder.cruise.delivery.snapshot.TaskScopedSettings
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A task's settings snapshot on the database: the value and level each task-scoped key records, the CI
 * toggle's fallback, the lookup's rules on whose rows count, the template of each prompt key, version 1 written once —
 * even by two at once — with the reason it was taken, and the task's rows going with it. On Acme (web, api) and Globex
 * (web) from [TenancyFixture]; shares SettingsLevelsIntegrationTest's application context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TaskSettingsSnapshotsServiceIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactions: PlatformTransactionManager

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "task-settings")
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM settings WHERE key = ? AND org_id IS NULL", DeliverySettingKeys.BOT_REVIEWERS_COUNT)
        resolver.evict()
        fixture.close()
    }

    @Test
    fun `each key records the raw value of the row that applies and its level, and no row as the default`() {
        val task = task(web, "TS-1")
        setting(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "50", web, project = false)
        setting(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "80", web)
        setting(DeliverySettingKeys.TDD_REQUIRED, "true", web, project = false)
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted) VALUES (?, '3', 'DELIVERY_SETTING', false)",
            DeliverySettingKeys.BOT_REVIEWERS_COUNT,
        )
        // Saved empty is a value as saved: a reader decides what empty means, the snapshot records the row.
        setting(DeliverySettingKeys.FRONTEND_PATHS, "", web)

        val version = TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, "kate@acme.example") }

        assertThat(version).isEqualTo(1)
        val values = TenantContext.run(web) { taskSettingsSnapshotsService.valuesOf(taskSettingsSnapshotsService.current(task.id!!)!!) }
        assertThat(values.keys).containsExactlyInAnyOrderElementsOf(TaskScopedSettings.keys)
        assertThat(values[DeliverySettingKeys.MAX_TURNS_PER_PHASE]).isEqualTo(SettingValue("80", SettingSource.PROJECT))
        assertThat(values[DeliverySettingKeys.TDD_REQUIRED]).isEqualTo(SettingValue("true", SettingSource.ORG))
        assertThat(values[DeliverySettingKeys.BOT_REVIEWERS_COUNT]).isEqualTo(SettingValue("3", SettingSource.PLATFORM))
        assertThat(values[DeliverySettingKeys.FRONTEND_PATHS]).isEqualTo(SettingValue("", SettingSource.PROJECT))
        assertThat(values[DeliverySettingKeys.EARLY_REVIEWERS_PHASE]).isEqualTo(SettingValue.DEFAULT)
    }

    /** The lookup's rules: another organization's row, and another project's of the same organization, are not this task's. */
    @Test
    fun `another organization's or another project's row is not picked`() {
        val task = task(web, "TS-2")
        setting(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "REVIEW", fixture.globexWeb, project = false)
        setting(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "REVIEW", fixture.globexWeb)
        setting(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, "false", fixture.acmeApi)

        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }

        val values = TenantContext.run(web) { taskSettingsSnapshotsService.valuesOf(taskSettingsSnapshotsService.current(task.id!!)!!) }
        assertThat(values[DeliverySettingKeys.EARLY_REVIEWERS_PHASE]).isEqualTo(SettingValue.DEFAULT)
        assertThat(values[DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED]).isEqualTo(SettingValue.DEFAULT)
    }

    @Test
    fun `each prompt key records the template a session reads - a project's, an organization's, a built-in text's hash`() {
        val task = task(web, "TS-3")
        val acme = fixture.acme.id!!
        template(acme, web.projectId, PromptKey.IMPLEMENT, 4, PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT) + "\nKeep it small.")
        template(acme, null, PromptKey.PLAN, 2, PromptTemplateCatalog.builtin(PromptKey.PLAN) + "\nName the risks.")
        template(acme, null, PromptKey.REVIEW, 1, PromptTemplateCatalog.builtin(PromptKey.REVIEW) + "\nBe brief.")
        // A project's text that no longer passes the checks is passed over for the organization's, as a session does.
        template(acme, web.projectId, PromptKey.REVIEW, 3, "Review it.")

        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }

        val prompts = TenantContext.run(web) { taskSettingsSnapshotsService.promptsOf(taskSettingsSnapshotsService.current(task.id!!)!!) }
        assertThat(prompts.keys).containsExactlyInAnyOrderElementsOf(PromptKey.entries.map { it.name })
        assertThat(prompts["IMPLEMENT"]).isEqualTo(TemplateUse(PromptSource.PROJECT, 4))
        assertThat(prompts["PLAN"]).isEqualTo(TemplateUse(PromptSource.ORG, 2))
        assertThat(prompts["REVIEW"]).isEqualTo(TemplateUse(PromptSource.ORG, 1))
        val builtin = prompts["RESEARCH"]!!
        assertThat(builtin).isEqualTo(TemplateUse(PromptSource.BUILTIN, null, PromptTemplateCatalog.builtinHash(PromptKey.RESEARCH)))
        assertThat(builtin.hash).hasSize(12).matches("[0-9a-f]{12}")
        val stored = jdbc.queryForObject("SELECT prompts::text FROM task_settings WHERE task_id = ?", String::class.java, task.id)
        assertThat(stored).contains(""""RESEARCH": {"hash": """).doesNotContain(""""IMPLEMENT": {"hash"""")
    }

    @Test
    fun `version 1 is written once, by its first start - START for a task that never ran, MID_TASK for one under way`() {
        val fresh = task(web, "TS-4")
        val underWay = task(web, "TS-5")
        TenantContext.run(web) {
            executions.save(
                PhaseExecution(
                    taskId = underWay.id,
                    kind = ExecutionKind.PHASE,
                    issueKey = "TS-5",
                    phaseKey = "PLAN",
                    state = ExecutionState.COMPLETED,
                ),
            )
        }

        val first = TenantContext.run(web) { taskSettingsSnapshotsService.ensure(fresh, "kate@acme.example") }
        val again = TenantContext.run(web) { taskSettingsSnapshotsService.ensure(fresh, "lena@acme.example") }
        val midTask = TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(underWay.id!!) }

        assertThat(first).isEqualTo(1)
        assertThat(again).isEqualTo(1)
        assertThat(rowsOf(fresh)).isEqualTo(1)
        val start = TenantContext.run(web) { taskSettingsSnapshotsService.current(fresh.id!!)!! }
        assertThat(start.reason).isEqualTo(SnapshotReason.START)
        assertThat(start.createdBy).isEqualTo("kate@acme.example")
        assertThat(start.changedKeys).isEqualTo("[]")
        assertThat(start.projectId).isEqualTo(web.projectId)
        assertThat(midTask!!.version).isEqualTo(1)
        assertThat(midTask.reason).isEqualTo(SnapshotReason.MID_TASK)
        assertThat(midTask.createdBy).isNull()
    }

    @Test
    fun `two writing version 1 at once write one row, and both get version 1`() {
        val task = task(web, "TS-6")
        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        try {
            val answers =
                (1..2).map {
                    pool.submit<Int?> {
                        go.await(5, TimeUnit.SECONDS)
                        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
                    }
                }
            go.countDown()

            assertThat(answers.map { it.get(20, TimeUnit.SECONDS) }).containsExactly(1, 1)
        } finally {
            pool.shutdownNow()
        }
        assertThat(rowsOf(task)).isEqualTo(1)
    }

    @Test
    fun `another project's task gets no snapshot, and asks for none`() {
        val other = task(fixture.acmeApi, "TS-7")

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(other.id!!) }).isNull()
        assertThat(rowsOf(other)).isZero()
    }

    @Test
    fun `drift lists a key whose value or level changed since the snapshot, with its value now`() {
        val task = task(web, "TS-8")
        setting(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, "false", web)
        setting(DeliverySettingKeys.PRIMARY_REPO, "core", web, project = false)
        val snapshot = TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(task.id!!)!! }
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.drift(snapshot) }).isEmpty()

        jdbc.update("UPDATE settings SET value = 'true' WHERE key = ? AND project_id = ?", DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, web.projectId)
        setting(DeliverySettingKeys.PRIMARY_REPO, "core", web)

        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.drift(snapshot) }).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                DeliverySettingKeys.RUN_TESTS_IN_SESSIONS to SettingValue("true", SettingSource.PROJECT),
                DeliverySettingKeys.PRIMARY_REPO to SettingValue("core", SettingSource.PROJECT),
            ),
        )
    }

    /** The table cascades with the task: a task deleted takes its snapshot with it, and one made again under its key starts anew. */
    @Test
    fun `a deleted task's snapshot goes with it, and a task made again under its key gets a version 1 of its own`() {
        val first = task(web, "TS-9")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(first, "kate@acme.example") }

        TenantContext.run(web) { tasks.deleteById(first.id!!) }

        assertThat(rowsOf(first)).isZero()
        val again = task(web, "TS-9")
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.ensure(again, "lena@acme.example") }).isEqualTo(1)
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.current(again.id!!)!!.createdBy }).isEqualTo("lena@acme.example")
    }

    /** A snapshot never fails what asked for it — a real database error inside the caller's transaction included. */
    @Test
    fun `a snapshot the database refuses leaves the transaction around it to commit`() {
        val task = task(web, "TS-90")
        jdbc.execute("ALTER TABLE task_settings ADD CONSTRAINT ck_refuse_every_row CHECK (false) NOT VALID")
        try {
            val version =
                TenantContext.run(web) {
                    TransactionTemplate(transactions).execute {
                        val version = taskSettingsSnapshotsService.ensure(task, null)
                        tasks.save(tasks.findById(task.id!!).orElseThrow().apply { summary = "Refunds, renamed" })
                        version
                    }
                }

            assertThat(version).isNull()
            assertThat(jdbc.queryForObject("SELECT summary FROM delivery_tasks WHERE id = ?", String::class.java, task.id))
                .isEqualTo("Refunds, renamed")
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task.id)).isZero()
        } finally {
            jdbc.execute("ALTER TABLE task_settings DROP CONSTRAINT ck_refuse_every_row")
        }
    }

    /** A start's snapshot is asked inside the write that accepts it and written once that write commits — never for one rolled back. */
    @Test
    fun `a start's snapshot is written once its transaction commits, and not for one that rolls back`() {
        val kept = task(web, "TS-91")
        val dropped = task(web, "TS-92")

        TenantContext.run(web) {
            TransactionTemplate(transactions).executeWithoutResult { status ->
                taskSettingsSnapshotsService.ensureAfterCommit(dropped, null)
                status.setRollbackOnly()
            }
            TransactionTemplate(transactions).executeWithoutResult {
                taskSettingsSnapshotsService.ensureAfterCommit(kept, "kate@acme.example")
                assertThat(taskSettingsSnapshotsService.current(kept.id!!)).describedAs("not before the commit").isNull()
            }
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, dropped.id)).isZero()
        assertThat(jdbc.queryForObject("SELECT created_by FROM task_settings WHERE task_id = ? AND version = 1", String::class.java, kept.id))
            .isEqualTo("kate@acme.example")
    }

    private fun task(
        tenant: Tenant,
        issueKey: String,
    ): DeliveryTask =
        TenantContext.run(tenant) {
            tasks.save(DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = "PLAN,IMPLEMENT,REVIEW", phase = DeliveryPhase.PLAN))
        }

    /** A row of [key] for [tenant]'s project — or, not [project], for its organization. */
    private fun setting(
        key: String,
        value: String,
        tenant: Tenant,
        project: Boolean = true,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            tenant.orgId,
            if (project) tenant.projectId else null,
        )
    }

    private fun template(
        orgId: UUID,
        projectId: UUID?,
        key: PromptKey,
        version: Int,
        body: String,
    ) {
        jdbc.update(
            "INSERT INTO prompt_templates (org_id, project_id, prompt_key, version, body) VALUES (?, ?, ?, ?, ?)",
            orgId,
            projectId,
            key.name,
            version,
            body,
        )
    }

    private fun rowsOf(task: DeliveryTask): Int =
        jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task.id)!!
}
