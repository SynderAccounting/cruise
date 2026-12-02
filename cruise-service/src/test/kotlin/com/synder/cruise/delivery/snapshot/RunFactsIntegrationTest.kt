package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionTimeLimit
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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
 * A run's facts on the database: a local run's drift from its snapshot and its launch facts, an external run's
 * drift kept at its claim, the model its CLI reported added beside them — and none of it undone by a save of the run's
 * entity loaded before. Shares SettingsLevelsIntegrationTest's context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class RunFactsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var facts: RunFacts

    @Autowired lateinit var runs: AgentRuns

    @Autowired lateinit var engines: AgentEngineRegistry

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactions: PlatformTransactionManager

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val json = ObjectMapper()
    private val web get() = fixture.acmeWeb
    private val claude get() = EngineChoice(requireNotNull(engines.byId(EngineId.CLAUDE.id)), "opus", AuthMethod.SUBSCRIPTION)

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "run-facts")
    }

    @AfterEach
    fun tearDown() {
        resolver.evict()
        fixture.close()
    }

    @Test
    fun `a local run's facts - no drift while nothing changed, the wall clock, the sandbox, whose GitHub token`() {
        val task = task("RF-1")
        val snapshot = TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(task.id!!)!! }

        val asPortal = read(TenantContext.run(web) { facts.forLocalRun(snapshot, readOnly = false, claude) })
        val asOwner =
            read(
                TenantContext.run(web) {
                    CredentialResolver.withCredentials(mapOf(TaskGitHubIdentityService.GITHUB_TOKEN_OWNER to "kate@acme.example")) {
                        facts.forLocalRun(snapshot, readOnly = false, claude)
                    }
                },
            )
        val readOnly = read(TenantContext.run(web) { facts.forLocalRun(snapshot, readOnly = true, claude) })

        assertThat(asPortal.path("drift").isObject).isTrue()
        assertThat(asPortal.path("drift").size()).isZero()
        assertThat(asPortal.path("sessionMaxMinutes").asLong()).isEqualTo(TenantContext.run(web) { SessionTimeLimit.minutes(resolver) })
        assertThat(asPortal.path("sandbox").asBoolean()).isEqualTo(TenantContext.run(web) { runs.sandboxed() })
        assertThat(asPortal.path("github").asText()).isEqualTo("PORTAL")
        assertThat(asOwner.path("github").asText()).isEqualTo("OWNER")
        assertThat(readOnly.has("github")).describedAs("a run that may only read gets no GitHub token").isFalse()
        assertThat(read(TenantContext.run(web) { facts.forLocalRun(null, readOnly = false, claude) }).has("drift"))
            .describedAs("no snapshot, no drift")
            .isFalse()
    }

    @Test
    fun `a local run's drift names a setting changed on the project since the snapshot, with its value now`() {
        val task = task("RF-2")
        val snapshot = TenantContext.run(web) { taskSettingsSnapshotsService.ensureSnapshot(task.id!!)!! }
        setting(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "42")

        val drift = read(TenantContext.run(web) { facts.forLocalRun(snapshot, readOnly = false, claude) }).path("drift")

        assertThat(drift.fieldNames().asSequence().toList()).containsExactly(DeliverySettingKeys.MAX_TURNS_PER_PHASE)
        assertThat(drift.path(DeliverySettingKeys.MAX_TURNS_PER_PHASE).path("from").asText()).isEqualTo("PROJECT")
        assertThat(drift.path(DeliverySettingKeys.MAX_TURNS_PER_PHASE).path("value").asText()).contains("42")
    }

    @Test
    fun `an external run's drift is kept at its claim, the reported model beside it, and a save of a copy undoes neither`() {
        val task = task("RF-3")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        val run =
            TenantContext.run(web) {
                executions.save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.PHASE,
                        issueKey = "RF-3",
                        repo = "core",
                        phaseKey = "IMPLEMENT",
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.CLAIMED,
                        settingsVersion = 1,
                    ),
                )
            }
        setting(DeliverySettingKeys.TDD_REQUIRED, "true")

        TenantContext.run(web) { facts.atClaim(run) }
        TenantContext.run(web) { facts.reportedModel(run.id!!, "claude-opus-4-1") }
        // The copy loaded before: its save writes its own columns, not the facts added since.
        TenantContext.run(web) { executions.save(run.apply { state = ExecutionState.COMPLETED }) }

        val stored = read(jdbc.queryForObject("SELECT run_facts::text FROM phase_executions WHERE id = ?", String::class.java, run.id))
        assertThat(
            stored
                .path("drift")
                .fieldNames()
                .asSequence()
                .toList(),
        ).containsExactly(DeliverySettingKeys.TDD_REQUIRED)
        assertThat(stored.path("reportedModel").asText()).isEqualTo("claude-opus-4-1")
        assertThat(jdbc.queryForObject("SELECT state FROM phase_executions WHERE id = ?", String::class.java, run.id)).isEqualTo("COMPLETED")
        val reread = TenantContext.run(web) { executions.findById(run.id!!).orElseThrow() }
        assertThat(read(reread.runFacts).path("reportedModel").asText()).isEqualTo("claude-opus-4-1")
    }

    @Test
    fun `a run with no snapshot version keeps no drift at its claim`() {
        val task = task("RF-4")
        val run =
            TenantContext.run(web) {
                executions.save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.PHASE,
                        issueKey = "RF-4",
                        phaseKey = "IMPLEMENT",
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.CLAIMED,
                    ),
                )
            }

        TenantContext.run(web) { facts.atClaim(run) }

        assertThat(jdbc.queryForObject("SELECT run_facts::text FROM phase_executions WHERE id = ?", String::class.java, run.id)).isNull()
    }

    /** A claim is never rolled back by its facts: a drift the database refuses is dropped, and the claim commits. */
    @Test
    fun `a drift the database refuses at a claim leaves the claim to commit`() {
        val task = task("RF-5")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        val run =
            TenantContext.run(web) {
                executions.save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.PHASE,
                        issueKey = "RF-5",
                        phaseKey = "IMPLEMENT",
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.PENDING,
                        settingsVersion = 1,
                    ),
                )
            }
        setting(DeliverySettingKeys.TDD_REQUIRED, "true")
        jdbc.execute("ALTER TABLE phase_executions ADD CONSTRAINT ck_no_run_facts CHECK (run_facts IS NULL) NOT VALID")
        try {
            TenantContext.run(web) {
                TransactionTemplate(transactions).executeWithoutResult {
                    val claimed = executions.save(executions.findById(run.id!!).orElseThrow().apply { state = ExecutionState.CLAIMED })
                    facts.atClaim(claimed)
                }
            }

            assertThat(jdbc.queryForObject("SELECT state FROM phase_executions WHERE id = ?", String::class.java, run.id)).isEqualTo("CLAIMED")
            assertThat(jdbc.queryForObject("SELECT run_facts::text FROM phase_executions WHERE id = ?", String::class.java, run.id)).isNull()
        } finally {
            jdbc.execute("ALTER TABLE phase_executions DROP CONSTRAINT ck_no_run_facts")
        }
    }

    private fun task(issueKey: String): DeliveryTask =
        TenantContext.run(web) {
            tasks.save(DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = "IMPLEMENT,REVIEW", phase = DeliveryPhase.IMPLEMENT))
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
    }

    private fun read(text: String?): JsonNode = json.readTree(requireNotNull(text) { "no facts" })
}
