package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.AgentResultRepo
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * An agent's result against a real database, with GitHub and Jira answered by mocks. The result is filed on the run as
 * it was read when the result arrived, and filing it takes seconds; a Stop, a full rework or an expired lease may take
 * the run back meanwhile. What this promises is about the run's row — that the result's ending lands only on a run still
 * claimed — so every check reads the row with plain SQL, and the taking back is another connection committing after the
 * run was read.
 *
 * Quartz is off: the scheduled lease sweep and review pass must not run alongside the result under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ExternalResultProcessorServiceIntegrationTest {
    @Autowired lateinit var externalResultProcessorService: ExternalResultProcessorService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var dataSource: DataSource

    @MockitoBean lateinit var gitHubClient: GitHubClient

    @MockitoBean lateinit var jiraClient: JiraClient

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** The repo targets go with the task (ON DELETE CASCADE); the runs have no foreign key and go by their key. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM phase_executions WHERE issue_key LIKE 'ERP-%'")
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'ERP-%'")
    }

    /** A task whose IMPLEMENT is out with an agent, and the run that agent claimed — as the database has it. */
    private fun claimedRun(key: String): Pair<UUID, UUID> {
        val taskId =
            tasks
                .save(DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING))
                .id!!
        targets.save(DeliveryRepoTarget(taskId = taskId, repo = "backend", branch = "$key-AI"))
        val runId =
            executions
                .save(
                    PhaseExecution(
                        taskId = taskId,
                        kind = ExecutionKind.PHASE,
                        issueKey = key,
                        repo = "backend",
                        branch = "$key-AI",
                        phaseKey = DeliveryPhase.IMPLEMENT.name,
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.CLAIMED,
                        claimToken = "tok",
                        claimedBy = "implement-bot",
                        startedAt = Instant.now(),
                        leaseExpiresAt = Instant.now().plusSeconds(3600),
                    ),
                ).id!!
        return taskId to runId
    }

    /** Another writer: its own thread, so its own connection and its own transaction, committed before this returns. */
    private fun commitElsewhere(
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

    private fun <T : Any> column(
        table: String,
        column: String,
        id: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $column FROM $table WHERE id = ?", type, id)

    private fun completed() =
        AgentResultRequest(
            claimToken = "tok",
            status = "COMPLETED",
            repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
            documents = listOf(AgentDocument(content = "# Executive Summary\nDone.")),
            summary = "done",
        )

    @Test
    fun `a result for a run a Stop took back meanwhile leaves the run abandoned, as the Stop left it`() {
        val (taskId, runId) = claimedRun("ERP-1")
        // Read when the result arrives, as the agent API reads it: still claimed under the token the result carries.
        val arrived = executions.findById(runId).get()
        commitElsewhere(
            "UPDATE phase_executions SET state = 'ABANDONED', error = 'stopped by the operator', claim_token = NULL, " +
                "finished_at = TIMESTAMP WITH TIME ZONE '2026-10-05 10:00:00+00' WHERE id = ?",
            runId,
        )

        externalResultProcessorService.process(arrived, completed())

        assertSoftly { softly ->
            softly.assertThat(column("phase_executions", "state", runId, String::class.java)).isEqualTo("ABANDONED")
            softly.assertThat(column("phase_executions", "error", runId, String::class.java)).isEqualTo("stopped by the operator")
            softly.assertThat(column("phase_executions", "claim_token", runId, String::class.java)).isNull()
            softly
                .assertThat(column("phase_executions", "finished_at", runId, Timestamp::class.java)?.toInstant())
                .isEqualTo(Instant.parse("2026-10-05T10:00:00Z"))
            softly
                .assertThat(column("delivery_tasks", "phase_status", taskId, String::class.java))
                .describedAs("nor does the result end the phase the run was taken back from")
                .isEqualTo("RUNNING")
        }
    }

    @Test
    fun `a failure reported for a run an expired lease took back leaves it abandoned, with the lease's reason`() {
        val (_, runId) = claimedRun("ERP-2")
        val arrived = executions.findById(runId).get()
        commitElsewhere(
            "UPDATE phase_executions SET state = 'ABANDONED', error = 'lease expired without a result', claim_token = NULL, " +
                "finished_at = now() WHERE id = ?",
            runId,
        )

        externalResultProcessorService.process(arrived, AgentResultRequest(claimToken = "tok", status = "FAILED", error = "tests would not pass"))

        assertThat(column("phase_executions", "state", runId, String::class.java)).isEqualTo("ABANDONED")
        assertThat(column("phase_executions", "error", runId, String::class.java)).isEqualTo("lease expired without a result")
    }

    @Test
    fun `a result for a run still claimed ends it, with no claim left for a late call`() {
        val (_, runId) = claimedRun("ERP-3")
        val arrived = executions.findById(runId).get()

        externalResultProcessorService.process(arrived, completed())

        assertSoftly { softly ->
            softly.assertThat(column("phase_executions", "state", runId, String::class.java)).isEqualTo("COMPLETED")
            softly.assertThat(column("phase_executions", "error", runId, String::class.java)).isNull()
            softly.assertThat(column("phase_executions", "claim_token", runId, String::class.java)).isNull()
            softly.assertThat(column("phase_executions", "finished_at", runId, Timestamp::class.java)).isNotNull()
        }
    }
}
