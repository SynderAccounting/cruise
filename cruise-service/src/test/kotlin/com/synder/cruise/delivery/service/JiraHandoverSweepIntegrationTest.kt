package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.jira.JiraClient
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
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The sweep that gives a QA hand-over an agent will not answer to a local session, against a real database. It reads the
 * agent's runs that look given up — one no agent took within the wait, one whose lease ran out — and abandons each before a
 * local session takes the hand-over. A claim or a heartbeat that lands after that read is the agent at work: the run stays
 * the agent's and nothing starts here, or the hand-over would be worked out twice and the agent's answer refused. Each
 * "meanwhile" is another connection committing right after the sweep's read and before its write; every check reads the
 * rows with plain SQL.
 *
 * Quartz is off: the scheduled sweep must not run alongside the one under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class JiraHandoverSweepIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var handovers: JiraHandoverRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskWriter: DeliveryTaskWriter

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** Where a local session would start: refused here, after the hand-over was handed to it. */
    private val sessions =
        mock(AgentSessionManager::class.java).also { sessions ->
            val refused = LocalSessionRefused("no session in this test")
            doThrow(refused).`when`(sessions).checkLaunch(anyUuid(), ArgumentMatchers.anyString(), ArgumentMatchers.anyBoolean())
        }

    /** The attempts and the runs go with their tasks, or by their key. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM phase_executions WHERE issue_key LIKE 'HSW-%'")
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'HSW-%'")
    }

    private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

    /** Task [key] in REVIEW, being handed over to QA by agent mac-1: RUNNING, with its running attempt. */
    private fun handingOver(key: String): UUID {
        val id =
            checkNotNull(
                tasks
                    .save(
                        DeliveryTask(
                            issueKey = key,
                            summary = "s",
                            phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                            phase = DeliveryPhase.REVIEW,
                            phaseStatus = PhaseStatus.RUNNING,
                        ),
                    ).id,
            )
        handovers.save(
            JiraHandover(
                taskId = id,
                phase = DeliveryPhase.REVIEW,
                trigger = JiraHandoverTrigger.APPROVE,
                requestedBy = "kate@acme.example",
                workedBy = AGENT,
            ),
        )
        return id
    }

    /** The hand-over run of task [taskId] ([key]) for agent mac-1, waiting for it since 20 minutes ago. */
    private fun waitingRun(
        taskId: UUID,
        key: String,
    ): UUID {
        val id = checkNotNull(executions.save(handoverRun(taskId, key, ExecutionState.PENDING)).id)
        jdbc.update("UPDATE phase_executions SET created_at = now() - interval '20 minutes' WHERE id = ?", id)
        return id
    }

    /** The hand-over run of task [taskId] ([key]) agent mac-1 claimed under the token `tok`, its lease run out a minute ago. */
    private fun lapsedRun(
        taskId: UUID,
        key: String,
    ): UUID =
        checkNotNull(
            executions
                .save(
                    handoverRun(taskId, key, ExecutionState.CLAIMED).apply {
                        claimedBy = "mac-1"
                        claimToken = "tok"
                        leaseExpiresAt = Instant.now().minus(1, ChronoUnit.MINUTES)
                        startedAt = Instant.now().minus(1, ChronoUnit.HOURS)
                    },
                ).id,
        )

    private fun handoverRun(
        taskId: UUID,
        key: String,
        state: ExecutionState,
    ) = PhaseExecution(
        taskId = taskId,
        kind = ExecutionKind.QA_HANDOVER,
        issueKey = key,
        phaseKey = DeliveryPhase.REVIEW.name,
        workerId = EXTERNAL_WORKER_ID,
        state = state,
        requiredAgent = "mac-1",
        returnStatus = PhaseStatus.WAITING_APPROVAL,
    )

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

    /** What agent mac-1's claim of a waiting run does to it (`AgentApiService.claim`). */
    private fun claimed(run: UUID) =
        meanwhile(
            "UPDATE phase_executions SET state = 'CLAIMED', claimed_by = 'mac-1', claim_token = 'tok', " +
                "lease_expires_at = now() + interval '120 minutes', started_at = now() WHERE id = ?",
            run,
        )

    /** What a heartbeat of the claim does to it ([PhaseExecutionRepository.extendLease]). */
    private fun heartbeat(run: UUID) = meanwhile("UPDATE phase_executions SET lease_expires_at = now() + interval '120 minutes' WHERE id = ?", run)

    /** The sweep over the real tasks, attempts and runs, the runs read through [runs]; what a sweep does not reach is mocked. */
    private fun sweep(runs: PhaseExecutionRepository = executions) {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getInt(DeliverySettingKeys.QA_HANDOVER_AGENT_WAIT_MINUTES, 15)).thenReturn(15)
        JiraHandoverService(
            tasks,
            taskWriter,
            taskLog,
            settings,
            JiraHandoverSettings(settings),
            handovers,
            mock(JiraClient::class.java),
            mock(JiraPhaseContextReader::class.java),
            mock(TaskJiraStatusService::class.java),
            mock(PhaseExecutorPolicyService::class.java),
            mock(ExternalAgentDispatchService::class.java),
            mock(PhaseExecutor::class.java),
            sessions,
            mock(GitExecutor::class.java),
            mock(PhaseDocumentReader::class.java),
            mock(TaskGitHubIdentityService::class.java),
            ObjectMapper(),
            runs,
            mock(PrReviewMonitorService::class.java),
            mock(DeliveryService::class.java),
        ).sweepAgentHandovers()
    }

    private fun <T : Any> run(
        column: String,
        id: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $column FROM phase_executions WHERE id = ?", type, id)

    private fun attempt(taskId: UUID): Map<String, Any?> =
        jdbc.queryForMap("SELECT state, worked_by, error FROM jira_handovers WHERE task_id = ? ORDER BY started_at DESC LIMIT 1", taskId)

    /** Whether a local session was asked to take task [taskId]'s hand-over: the first thing one does is ask the launch gate. */
    private fun handedToALocalSession(taskId: UUID): Boolean =
        mockingDetails(sessions).invocations.any { it.method.name == "checkLaunch" && it.arguments.first() == taskId }

    @Test
    fun `a hand-over no agent took within the wait is abandoned, and a local session takes it`() {
        val task = handingOver("HSW-1")
        val run = waitingRun(task, "HSW-1")

        sweep()

        assertThat(run("state", run, String::class.java)).isEqualTo("ABANDONED")
        assertThat(run("error", run, String::class.java)).isEqualTo("agent mac-1 did not take it within 15 min")
        assertThat(run("finished_at", run, Timestamp::class.java)).isNotNull()
        assertThat(attempt(task)["worked_by"]).isEqualTo("local session")
        assertThat(handedToALocalSession(task)).isTrue()
    }

    /** The sweep read the run waiting, and saved the copy it read as abandoned over the claim: the agent and a local session both worked. */
    @Test
    fun `a claim that lands while the sweep is under way keeps the hand-over the agent's, and nothing starts here`() {
        val task = handingOver("HSW-2")
        val run = waitingRun(task, "HSW-2")

        sweep(ReadThen(executions) { found -> if (found.any { it.id == run }) claimed(run) })

        assertThat(run("state", run, String::class.java)).describedAs("the run the agent claimed").isEqualTo("CLAIMED")
        assertThat(run("claim_token", run, String::class.java)).isEqualTo("tok")
        assertThat(run("error", run, String::class.java)).isNull()
        assertThat(attempt(task)).containsEntry("state", "RUNNING").containsEntry("worked_by", AGENT)
        assertThat(handedToALocalSession(task)).describedAs("a local session was asked to take it").isFalse()
    }

    @Test
    fun `a hand-over whose lease ran out is abandoned, and a local session takes it`() {
        val task = handingOver("HSW-3")
        val run = lapsedRun(task, "HSW-3")

        sweep()

        assertThat(run("state", run, String::class.java)).isEqualTo("ABANDONED")
        assertThat(run("error", run, String::class.java)).isEqualTo("agent mac-1 took it and stopped answering")
        assertThat(run("claim_token", run, String::class.java)).isNull()
        assertThat(attempt(task)["worked_by"]).isEqualTo("local session")
        assertThat(handedToALocalSession(task)).isTrue()
    }

    /**
     * The sweep read the lease run out, and saved the copy it read as abandoned over the heartbeat: the run was taken from
     * its agent, whose answer then got a 409, and a local session worked the hand-over out again.
     */
    @Test
    fun `a heartbeat that lands while the sweep is under way keeps the hand-over the agent's, and nothing starts here`() {
        val task = handingOver("HSW-4")
        val run = lapsedRun(task, "HSW-4")

        sweep(ReadThen(executions) { found -> if (found.any { it.id == run }) heartbeat(run) })

        assertThat(run("state", run, String::class.java)).describedAs("the run its heartbeat kept").isEqualTo("CLAIMED")
        assertThat(run("claim_token", run, String::class.java)).isEqualTo("tok")
        assertThat(run("lease_expires_at", run, Timestamp::class.java)?.toInstant()).isAfter(Instant.now())
        assertThat(attempt(task)).containsEntry("state", "RUNNING").containsEntry("worked_by", AGENT)
        assertThat(handedToALocalSession(task)).describedAs("a local session was asked to take it").isFalse()
    }

    /** The runs as the database has them, with [afterRead] given what each read of the sweep found, before it writes. */
    private class ReadThen(
        private val runs: PhaseExecutionRepository,
        private val afterRead: (List<PhaseExecution>) -> Unit,
    ) : PhaseExecutionRepository by runs {
        override fun findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
            state: ExecutionState,
            workerId: String,
            kind: ExecutionKind,
        ): List<PhaseExecution> = runs.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(state, workerId, kind).also(afterRead)

        override fun findByStateAndWorkerIdAndLeaseExpiresAtBefore(
            state: ExecutionState,
            workerId: String,
            cutoff: Instant,
        ): List<PhaseExecution> = runs.findByStateAndWorkerIdAndLeaseExpiresAtBefore(state, workerId, cutoff).also(afterRead)
    }

    private companion object {
        const val AGENT = "agent mac-1"
    }
}
