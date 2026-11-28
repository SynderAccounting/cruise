package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The two questions restart and hang recovery asks the run records ([com.synder.cruise.delivery.service.SideSessionRecovery]),
 * against a real database: which of a task's own local runs came last, and the latest few of them in order. A bug fix's
 * run carries the parent task's id and an external agent's run its own worker id; neither is an answer.
 *
 * Quartz is off: the scheduled passes must not write runs alongside the ones under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class PhaseExecutionRepositoryIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val taskKinds = listOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER)

    private val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    /** The runs have no foreign key and go by their key. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM phase_executions WHERE issue_key LIKE 'PER-%'")
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'PER-%'")
    }

    private fun task(key: String): UUID =
        tasks.save(DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.RUNNING)).id!!

    /** A run of [taskId] created [minutesAgo] minutes ago — the time set in SQL, so the order does not hang on the clock. */
    private fun run(
        taskId: UUID,
        kind: ExecutionKind,
        minutesAgo: Long,
        workerId: String = LOCAL_WORKER_ID,
        returnStatus: PhaseStatus? = null,
    ): UUID {
        val id =
            executions
                .save(
                    PhaseExecution(
                        taskId = taskId,
                        kind = kind,
                        issueKey = "PER-RUN",
                        repo = "core",
                        phaseKey = "REVIEW",
                        workerId = workerId,
                        state = ExecutionState.RUNNING,
                        returnStatus = returnStatus,
                    ),
                ).id!!
        jdbc.update("UPDATE phase_executions SET created_at = ? WHERE id = ?", Timestamp.from(now.minusSeconds(minutesAgo * 60)), id)
        return id
    }

    @Test
    fun `the latest of the task's own local runs answers, whatever ran beside it`() {
        val taskId = task("PER-1")
        val other = task("PER-2")
        run(taskId, ExecutionKind.PHASE, minutesAgo = 180)
        val side = run(taskId, ExecutionKind.REVIEW_REWORK, minutesAgo = 120, returnStatus = PhaseStatus.PENDING)
        run(taskId, ExecutionKind.BUGFIX, minutesAgo = 60)
        run(taskId, ExecutionKind.REVIEW_REWORK, minutesAgo = 30, workerId = "external")
        run(other, ExecutionKind.QA_REWORK, minutesAgo = 1)

        val latest = executions.findFirstByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(taskId, LOCAL_WORKER_ID, taskKinds)

        assertThat(latest?.id).isEqualTo(side)
        assertThat(latest?.returnStatus).isEqualTo(PhaseStatus.PENDING)
    }

    @Test
    fun `the latest few of the task's own local runs come newest first, no more than asked`() {
        val taskId = task("PER-3")
        run(taskId, ExecutionKind.PHASE, minutesAgo = 180)
        val middle = run(taskId, ExecutionKind.REVIEW_REWORK, minutesAgo = 120)
        run(taskId, ExecutionKind.BUGFIX, minutesAgo = 90)
        val newest = run(taskId, ExecutionKind.QA_REWORK, minutesAgo = 60)

        val latest = executions.findByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(taskId, LOCAL_WORKER_ID, taskKinds, PageRequest.of(0, 2))

        assertThat(latest.map { it.id }).containsExactly(newest, middle)
    }
}
