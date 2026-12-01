package com.synder.cruise.delivery.external.service

import com.synder.cruise.configuration.JacksonConfiguration
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.AgentClaimPayloadBuilder
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.JiraImageStore
import com.synder.cruise.delivery.service.PhaseTimeline
import com.synder.cruise.delivery.service.RepoTargetTeardownService
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.server.ResponseStatusException

/**
 * The lease of an external agent's run against a real database. What keeps the lease alive changes the run while others
 * may be taking it back — an operator's Stop abandons it, a result ends it — so what this promises is about the run's row:
 * each write lands only on the run as its guard found it, and never puts back what somebody else changed meanwhile. Every
 * check reads the row with plain SQL, and every "meanwhile" is another connection committing while the write is under way:
 * at the moment the write reads its setting, after it was asked for and before it lands.
 *
 * Quartz is off: the scheduled lease sweep must not run alongside the one under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ExternalLeaseIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var taskWriter: DeliveryTaskWriter

    @Autowired lateinit var phaseTimeline: PhaseTimeline

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** The runs have no foreign key and go by their key. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM phase_executions WHERE issue_key LIKE 'ELT-%'")
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'ELT-%'")
    }

    private fun task(key: String): UUID =
        tasks.save(DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING)).id!!

    /** An IMPLEMENT run of a new task [key], claimed under the token `tok`, its lease ending at [leaseEnds]. */
    private fun claimedRun(
        key: String,
        leaseEnds: Instant,
    ): UUID =
        executions
            .save(
                PhaseExecution(
                    taskId = task(key),
                    kind = ExecutionKind.PHASE,
                    issueKey = key,
                    repo = "backend",
                    branch = "$key-AI",
                    phaseKey = DeliveryPhase.IMPLEMENT.name,
                    workerId = EXTERNAL_WORKER_ID,
                    state = ExecutionState.CLAIMED,
                    claimedBy = "implement-bot-1",
                    claimToken = "tok",
                    leaseExpiresAt = leaseEnds,
                    startedAt = Instant.now(),
                ),
            ).id!!

    /** Another writer: its own thread, so its own connection and its own transaction, committed before this returns. */
    private fun meanwhile(
        sql: String,
        vararg args: Any,
    ) {
        val other = Executors.newSingleThreadExecutor()
        try {
            other.submit { jdbc.update(sql, *args) }.get(30, TimeUnit.SECONDS)
        } finally {
            other.shutdownNow()
        }
    }

    /** What an operator's Stop does to a run ([ExternalAgentDispatchService.abandonActive]). */
    private fun stop(run: UUID) =
        meanwhile(
            "UPDATE phase_executions SET state = 'ABANDONED', error = 'stopped by the operator', claim_token = NULL, finished_at = now() " +
                "WHERE id = ?",
            run,
        )

    private fun <T : Any> column(
        column: String,
        run: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $column FROM phase_executions WHERE id = ?", type, run)

    /**
     * Settings at their defaults — a lease of 120 minutes, 3 lapses in a row before a run is not queued again — with
     * [whileRead] run each time the write under test reads one: after it was asked for and before it lands.
     */
    private fun settings(whileRead: () -> Unit = {}): DeliverySettingsResolver =
        mock(DeliverySettingsResolver::class.java).also { settings ->
            `when`(settings.getInt(anyString(), anyInt())).thenAnswer {
                whileRead()
                it.arguments[1]
            }
        }

    /** The agent API over the real runs; what a heartbeat does not touch is mocked. */
    private fun agentApi(settings: DeliverySettingsResolver): AgentApiService =
        AgentApiService(
            executions,
            tasks,
            agents,
            settings,
            mock(AgentClaimPayloadBuilder::class.java),
            mock(ExternalResultProcessorService::class.java),
            mock(JiraImageStore::class.java),
            mock(QaAgentService::class.java),
            taskLog,
        )

    @Test
    fun `a heartbeat on a live claim moves its lease on and leaves the claim as it is`() {
        val run = claimedRun("ELT-1", leaseEnds = Instant.now().plus(5, ChronoUnit.MINUTES))
        val before = Instant.now()

        agentApi(settings()).heartbeat(run, "tok")

        assertThat(column("lease_expires_at", run, Timestamp::class.java)?.toInstant())
            .isAfterOrEqualTo(before.plus(120, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS))
        assertThat(column("state", run, String::class.java)).isEqualTo("CLAIMED")
        assertThat(column("claim_token", run, String::class.java)).isEqualTo("tok")
    }

    /** The heartbeat read the run claimed, and wrote its whole copy back after the Stop: the run was claimed again. */
    @Test
    fun `a Stop that lands while a heartbeat is under way stands, and the heartbeat is told its claim is stale`() {
        val run = claimedRun("ELT-2", leaseEnds = Instant.now().plus(5, ChronoUnit.MINUTES))

        val outcome = runCatching { agentApi(settings { stop(run) }).heartbeat(run, "tok") }

        assertThat(column("state", run, String::class.java)).describedAs("the run the Stop abandoned").isEqualTo("ABANDONED")
        assertThat(column("claim_token", run, String::class.java)).isNull()
        assertThat(column("error", run, String::class.java)).isEqualTo("stopped by the operator")
        assertThat(outcome.exceptionOrNull())
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { refused ->
                assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(refused.reason).isEqualTo("stale claim")
            }
    }

    @Test
    fun `a heartbeat with another claim's token is a 409 and moves no lease`() {
        val leaseEnds = Instant.now().plus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS)
        val run = claimedRun("ELT-3", leaseEnds = leaseEnds)

        val outcome = runCatching { agentApi(settings()).heartbeat(run, "another") }

        assertThat((outcome.exceptionOrNull() as? ResponseStatusException)?.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(column("lease_expires_at", run, Timestamp::class.java)?.toInstant()).isEqualTo(leaseEnds)
    }

    // ── The lease sweep ──────────────────────────────────────────────────────────

    /** The lease sweep over the real runs and tasks; what a sweep does not touch is mocked. */
    private fun dispatch(settings: DeliverySettingsResolver): ExternalAgentDispatchService =
        ExternalAgentDispatchService(
            executions,
            settings,
            mock(TaskGitHubIdentityService::class.java),
            phaseTimeline,
            mock(GitHubClient::class.java),
            mock(PhaseDocumentReader::class.java),
            mock(PhaseDocumentStore::class.java),
            mock(DocumentStorageTargets::class.java),
            mock(PhaseExecutorPolicyService::class.java),
            JacksonConfiguration().objectMapper(),
            mock(RepoTargetTeardownService::class.java),
            taskLog,
            taskWriter,
        )

    /** A claimed run of a new task [key] whose lease ran out a minute ago. */
    private fun expiredRun(key: String): UUID = claimedRun(key, leaseEnds = Instant.now().minus(1, ChronoUnit.MINUTES))

    /** The runs of [key] the sweep queued besides [run], as `state attempt lease_expiries`. */
    private fun queuedAgain(
        key: String,
        run: UUID,
    ): List<String?> =
        jdbc.queryForList(
            "SELECT state || ' ' || attempt || ' ' || lease_expiries FROM phase_executions WHERE issue_key = ? AND id <> ?",
            String::class.java,
            key,
            run,
        )

    @Test
    fun `the sweep abandons a run whose lease ran out and queues its work again`() {
        val run = expiredRun("ELT-4")

        dispatch(settings()).sweepExpiredLeases()

        assertThat(column("state", run, String::class.java)).isEqualTo("ABANDONED")
        assertThat(column("error", run, String::class.java)).isEqualTo("lease expired without a result")
        assertThat(column("claim_token", run, String::class.java)).isNull()
        assertThat(column("finished_at", run, Timestamp::class.java)).isNotNull()
        assertThat(queuedAgain("ELT-4", run)).containsExactly("PENDING 2 1")
    }

    /** The sweep read the lease expired and saved the copy it read as abandoned: the live run was taken from its agent. */
    @Test
    fun `a heartbeat that lands while the sweep is under way keeps the run its agent's, and nothing is queued again`() {
        val run = expiredRun("ELT-5")

        dispatch(settings { meanwhile("UPDATE phase_executions SET lease_expires_at = now() + interval '120 minutes' WHERE id = ?", run) })
            .sweepExpiredLeases()

        assertThat(column("state", run, String::class.java)).describedAs("the run its heartbeat kept").isEqualTo("CLAIMED")
        assertThat(column("claim_token", run, String::class.java)).isEqualTo("tok")
        assertThat(queuedAgain("ELT-5", run)).isEmpty()
    }

    /** What filing a result does to the run ([PhaseExecutionRepository.closeClaim]) lands after the sweep read it. */
    @Test
    fun `a result that lands while the sweep is under way stands, and nothing is queued again`() {
        val run = expiredRun("ELT-6")

        dispatch(settings { meanwhile("UPDATE phase_executions SET state = 'COMPLETED', claim_token = NULL, finished_at = now() WHERE id = ?", run) })
            .sweepExpiredLeases()

        assertThat(column("state", run, String::class.java)).describedAs("the run its result ended").isEqualTo("COMPLETED")
        assertThat(column("error", run, String::class.java)).isNull()
        assertThat(queuedAgain("ELT-6", run)).isEmpty()
    }
}
