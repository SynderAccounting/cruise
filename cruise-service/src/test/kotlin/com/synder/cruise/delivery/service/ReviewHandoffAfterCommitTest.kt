package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Why the review handoff is called inline rather than deferred to after the phase move commits.
 *
 * Deferring it was the obvious way to stop the handoff's network calls from being made inside the approval's
 * transaction — which [DeliveryService.advancePhase] no longer holds: its move is a short transaction of its own, and
 * the handoff runs after it with no transaction open — and it does not work: a repository save made from an
 * `afterCommit` callback is silently lost. The callback runs, so the Jira transition and the GitHub review
 * requests — external calls, outside JPA — really happen, while `reviewersRequested` never reaches the
 * database. That is the worst possible shape for this feature: the mark that makes [ReviewHandoffService]
 * idempotent is exactly what would go missing, so every later pass would ask GitHub to review the same pull
 * request again, and nothing would look wrong.
 *
 * Both cases below are characterisation, not aspiration. The first is the trap, pinned so that "just move it
 * to afterCommit" cannot be re-adopted without this failing. The second records the one propagation that does
 * persist, and that the `cascade = [PERSIST, MERGE]` on the EAGER [DeliveryTask.repoTargets] does carry a
 * child's column through a merge of a detached parent — so if the handoff is ever moved off the inline path,
 * that is the shape it has to take.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class ReviewHandoffAfterCommitTest {
    @Autowired lateinit var taskRepository: DeliveryTaskRepository

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private var taskId: UUID? = null

    private fun tx() = TransactionTemplate(transactionManager)

    /** The repo-target rows go with it: the task_id foreign key is ON DELETE CASCADE. */
    @AfterEach
    fun removeTheTask() {
        taskId?.let { id -> tx().executeWithoutResult { taskRepository.deleteById(id) } }
    }

    @Test
    fun `a save from an afterCommit callback is silently lost, though the callback does run`() {
        val id = aTaskWithOneTarget()
        var fired = false

        tx().executeWithoutResult {
            val task = taskRepository.findById(id).orElseThrow()
            task.phase = DeliveryPhase.REVIEW
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        fired = true
                        task.jiraStatus = "Ready for Review"
                        task.repoTargets.single().reviewersRequested = "alice, bob"
                        taskRepository.save(task)
                    }
                },
            )
        }

        val fresh = tx().execute { taskRepository.findById(id).orElseThrow() }!!
        assertTrue(fired, "the callback itself fires — which is what makes the lost write so quiet")
        assertEquals(DeliveryPhase.REVIEW, fresh.phase, "the transaction's own write committed normally")
        assertNull(fresh.jiraStatus, "the save in afterCommit reached nothing: it joins a transaction already over")
        assertNull(fresh.repoTargets.single().reviewersRequested, "and so the idempotence mark is never stored")
    }

    @Test
    fun `the same write persists when the callback opens a transaction of its own`() {
        val id = aTaskWithOneTarget()

        tx().executeWithoutResult {
            val task = taskRepository.findById(id).orElseThrow()
            task.phase = DeliveryPhase.REVIEW
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        val ownTransaction = TransactionTemplate(transactionManager)
                        ownTransaction.propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
                        ownTransaction.executeWithoutResult {
                            task.jiraStatus = "Ready for Review"
                            task.repoTargets.single().reviewersRequested = "alice, bob"
                            taskRepository.save(task)
                        }
                    }
                },
            )
        }

        val fresh = tx().execute { taskRepository.findById(id).orElseThrow() }!!
        assertEquals("Ready for Review", fresh.jiraStatus, "the detached task merges cleanly")
        assertEquals(
            "alice, bob",
            fresh.repoTargets.single().reviewersRequested,
            "and the merge cascades to the repo target, which the handoff never saves itself",
        )
    }

    private fun aTaskWithOneTarget(): UUID {
        val issueKey = "AC-${UUID.randomUUID().toString().take(8)}"
        val id =
            tx().execute {
                val task = taskRepository.save(DeliveryTask(issueKey = issueKey, phase = DeliveryPhase.IMPLEMENT))
                task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "$issueKey-AI"))
                taskRepository.save(task).id!!
            }!!
        taskId = id
        return id
    }
}
