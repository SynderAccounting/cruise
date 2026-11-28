package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * When an accepted start reaches the pool, against the real transaction manager. A start accepted inside a transaction
 * has written the task in that transaction, and the worker reads the task fresh on a thread of its own: handed over
 * before the commit, it would find the task as it was before. Rolled back, the start's writes are gone, so the start has
 * to go too. (Approve & Run Next accepted the next phase's start inside the approval's transaction until the approval
 * stopped holding one; any caller that starts inside a transaction still gets this.)
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class PhaseStartsHandOffIntegrationTest {
    @Autowired lateinit var starts: PhaseStarts

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var writer: DeliveryTaskWriter

    private fun transaction() = TransactionTemplate(transactionManager)

    @Test
    fun `a start accepted inside a transaction is prepared once the transaction has committed, not before`() {
        val taskId = UUID.randomUUID()
        val prepared = CountDownLatch(1)

        transaction().executeWithoutResult {
            val start = starts.begin(taskId, "PSH-1")
            starts.handOff(start) { prepared.countDown() }
            assertThat(prepared.await(500, TimeUnit.MILLISECONDS)).describedAs("nothing is prepared while the transaction is open").isFalse()
        }

        assertThat(prepared.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(starts.awaitFinished(taskId, Duration.ofSeconds(10))).isTrue()
        assertThat(sessions.isBusy(taskId)).describedAs("the slot is given back once the preparation is over").isFalse()
    }

    /**
     * A write made from a transaction's completion joins the transaction that has just ended and is lost: the refused
     * start is reported from a thread of its own, so what the report writes on the task is kept.
     */
    @Test
    fun `a start the pool refuses once the transaction has committed is reported, and what the report writes is kept`() {
        val refusing = PhaseStarts(sessions) { throw RejectedExecutionException("the pool is shut down") }
        val id =
            tasks
                .save(
                    DeliveryTask(issueKey = "PSH-3", phases = "IMPLEMENT", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING),
                ).id!!
        val reported = CountDownLatch(1)
        try {
            transaction().executeWithoutResult {
                val start = refusing.begin(id, "PSH-3")
                refusing.handOff(start, onRefused = {
                    writer.update(id) { it.phaseStatus = PhaseStatus.FAILED }
                    reported.countDown()
                }) {}
            }

            assertThat(reported.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(tasks.findById(id).orElseThrow().phaseStatus).isEqualTo(PhaseStatus.FAILED)
            assertThat(sessions.isBusy(id)).isFalse()
        } finally {
            tasks.deleteById(id)
        }
    }

    @Test
    fun `a start accepted inside a transaction that rolls back is given up - its slot and its place are free again`() {
        val taskId = UUID.randomUUID()
        var prepared = false

        transaction().executeWithoutResult { status ->
            val start = starts.begin(taskId, "PSH-2")
            starts.handOff(start) { prepared = true }
            status.setRollbackOnly()
        }

        assertThat(starts.isPreparing(taskId)).isFalse()
        assertThat(sessions.isBusy(taskId)).isFalse()
        assertThat(prepared).isFalse()
        // The task can be started again: its place is free.
        starts.abandon(starts.begin(taskId, "PSH-2"))
    }
}
