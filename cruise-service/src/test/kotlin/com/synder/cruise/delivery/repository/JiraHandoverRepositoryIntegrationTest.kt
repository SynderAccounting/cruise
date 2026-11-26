package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.tenancy.AsSeedProject
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The QA hand-over's attempts against a real database: what the unique index allows — one running attempt per task, as
 * many ended ones as it likes — what a lock finds, the latest attempt, and an attempt going with its task.
 *
 * Quartz is off: the scheduled passes must not touch the tasks under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class JiraHandoverRepositoryIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var handovers: JiraHandoverRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val transaction by lazy { TransactionTemplate(transactionManager) }

    /** The attempts go with their tasks. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'JHR-%'")
    }

    private fun task(key: String): UUID =
        tasks.save(DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.RUNNING)).id!!

    private fun attempt(
        taskId: UUID,
        state: JiraHandoverState = JiraHandoverState.RUNNING,
        startedAt: Instant = Instant.now(),
    ) = JiraHandover(
        taskId = taskId,
        phase = DeliveryPhase.REVIEW,
        trigger = JiraHandoverTrigger.APPROVE,
        requestedBy = "kate@acme.example",
        workedBy = "local session",
        state = state,
        startedAt = startedAt,
    )

    @Test
    fun `a task has one running attempt at most, and as many ended ones as it was retried`() {
        val taskId = task("JHR-1")
        handovers.saveAndFlush(attempt(taskId, JiraHandoverState.FAILED))
        handovers.saveAndFlush(attempt(taskId, JiraHandoverState.WRITTEN))
        handovers.saveAndFlush(attempt(taskId))

        assertThatThrownBy { handovers.saveAndFlush(attempt(taskId)) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(handovers.findAll().filter { it.taskId == taskId }).hasSize(3)
    }

    @Test
    fun `two tasks run their hand-overs side by side`() {
        handovers.saveAndFlush(attempt(task("JHR-2")))
        handovers.saveAndFlush(attempt(task("JHR-3")))

        assertThat(handovers.findAll().count { it.state == JiraHandoverState.RUNNING }).isGreaterThanOrEqualTo(2)
    }

    @Test
    fun `the running attempt is found locked, and failing it frees the task for the next one`() {
        val taskId = task("JHR-4")
        handovers.saveAndFlush(attempt(taskId))

        val failed = transaction.execute { handovers.failRunning(taskId, "stopped by kate@acme.example") }

        assertThat(failed).isNotNull()
        val stored = handovers.findFirstByTaskIdOrderByStartedAtDesc(taskId)!!
        assertThat(stored.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(stored.error).isEqualTo("stopped by kate@acme.example")
        assertThat(stored.finishedAt).isNotNull()
        assertThat(transaction.execute { handovers.lockRunning(taskId) }).isNull()
        handovers.saveAndFlush(attempt(taskId))
        assertThat(handovers.existsByTaskIdAndState(taskId, JiraHandoverState.RUNNING)).isTrue()
    }

    @Test
    fun `the latest attempt is the one started last`() {
        val taskId = task("JHR-5")
        val now = Instant.now()
        handovers.saveAndFlush(attempt(taskId, JiraHandoverState.FAILED, startedAt = now.minusSeconds(600)))
        handovers.saveAndFlush(attempt(taskId, JiraHandoverState.WRITTEN, startedAt = now.minusSeconds(60)))

        assertThat(handovers.findFirstByTaskIdOrderByStartedAtDesc(taskId)!!.state).isEqualTo(JiraHandoverState.WRITTEN)
        assertThat(handovers.findFirstByTaskIdAndStateOrderByStartedAtDesc(taskId, JiraHandoverState.FAILED)).isNotNull()
    }

    @Test
    fun `a task deleted takes its attempts with it`() {
        val taskId = task("JHR-6")
        handovers.saveAndFlush(attempt(taskId, JiraHandoverState.FAILED))

        jdbc.update("DELETE FROM delivery_tasks WHERE id = ?", taskId)

        assertThat(handovers.findFirstByTaskIdOrderByStartedAtDesc(taskId)).isNull()
    }
}
