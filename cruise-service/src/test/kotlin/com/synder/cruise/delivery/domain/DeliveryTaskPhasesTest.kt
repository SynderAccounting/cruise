package com.synder.cruise.delivery.domain

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeliveryTaskPhasesTest {
    @Test
    fun `phasesList parses CSV in canonical order`() {
        val task = DeliveryTask(issueKey = "ACME-1", phases = "IMPLEMENT,RESEARCH")
        assertEquals(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.IMPLEMENT), task.phasesList())
    }

    @Test
    fun `phasesList empty falls back to the full set (no DONE)`() {
        val task = DeliveryTask(issueKey = "ACME-2", phases = "")
        assertEquals(
            listOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.DESIGN,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
                DeliveryPhase.PREPARATION,
                DeliveryPhase.TESTING,
                DeliveryPhase.TEST_RESULT,
            ),
            task.phasesList(),
        )
    }

    @Test
    fun `hasQaPhases follows the phase snapshot, and an empty snapshot means the full set`() {
        assertTrue(DeliveryTask(issueKey = "ACME-1", phases = "IMPLEMENT,REVIEW,TESTING").hasQaPhases())
        assertFalse(DeliveryTask(issueKey = "ACME-1", phases = "IMPLEMENT,REVIEW").hasQaPhases())
        assertTrue(DeliveryTask(issueKey = "ACME-1").hasQaPhases())
    }

    @Test
    fun `phaseAfter is the next phase of the task's own sequence, and DONE after its last one`() {
        val task = DeliveryTask(issueKey = "ACME-1", phases = "RESEARCH,IMPLEMENT,REVIEW", phase = DeliveryPhase.IMPLEMENT)
        assertEquals(DeliveryPhase.REVIEW, task.phaseAfter())
        assertEquals(DeliveryPhase.IMPLEMENT, task.phaseAfter(DeliveryPhase.RESEARCH))
        assertEquals(DeliveryPhase.DONE, task.phaseAfter(DeliveryPhase.REVIEW))
        assertEquals(DeliveryPhase.DONE, DeliveryTask(issueKey = "ACME-1", phases = "RESEARCH", phase = DeliveryPhase.RESEARCH).phaseAfter())
    }

    @Test
    fun `phaseAfter a phase the task does not have is DONE, as the phase mover has it`() {
        assertEquals(DeliveryPhase.DONE, DeliveryTask(issueKey = "ACME-1", phases = "RESEARCH,IMPLEMENT").phaseAfter(DeliveryPhase.PLAN))
    }

    // ── dropPhase ──────────────────────────────────────────────────────────────

    @Test
    fun `dropPhase removes a later phase and keeps the rest in order`() {
        val task = DeliveryTask(issueKey = "ACME-3", phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT", phase = DeliveryPhase.PREPARATION)

        assertTrue(task.dropPhase(DeliveryPhase.TEST_RESULT))

        assertEquals(
            listOf(DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW, DeliveryPhase.PREPARATION, DeliveryPhase.TESTING),
            task.phasesList(),
        )
    }

    @Test
    fun `dropPhase refuses the phase the task is on`() {
        val task = DeliveryTask(issueKey = "ACME-4", phases = "IMPLEMENT,REVIEW,TESTING,TEST_RESULT", phase = DeliveryPhase.TEST_RESULT)

        assertFalse(task.dropPhase(DeliveryPhase.TEST_RESULT))

        assertTrue(DeliveryPhase.TEST_RESULT in task.phasesList())
    }

    @Test
    fun `dropPhase ignores a phase that is not enabled`() {
        val task = DeliveryTask(issueKey = "ACME-5", phases = "IMPLEMENT,REVIEW", phase = DeliveryPhase.REVIEW)

        assertFalse(task.dropPhase(DeliveryPhase.TEST_RESULT))

        assertEquals("IMPLEMENT,REVIEW", task.phases)
    }

    @Test
    fun `dropPhase on an empty snapshot writes the full set minus the phase`() {
        // An empty CSV means "every phase"; dropping one has to make that explicit, or the drop is lost.
        val task = DeliveryTask(issueKey = "ACME-6", phases = "", phase = DeliveryPhase.TESTING)

        assertTrue(task.dropPhase(DeliveryPhase.TEST_RESULT))

        assertFalse(DeliveryPhase.TEST_RESULT in task.phasesList())
        assertTrue(DeliveryPhase.RESEARCH in task.phasesList())
    }

    // ── clarification rounds ───────────────────────────────────────────────────

    private fun round(
        task: DeliveryTask,
        n: Int,
        answered: Boolean,
    ) = QaClarification(
        taskId = java.util.UUID.randomUUID(),
        phase = task.phase,
        round = n,
        question = "q$n",
        askedAt = Instant.now(),
        answeredAt = if (answered) Instant.now() else null,
    )

    @Test
    fun `the next round is one past the highest, starting at one`() {
        val task = DeliveryTask(issueKey = "ACME-7", phase = DeliveryPhase.PREPARATION)
        assertEquals(1, task.nextClarificationRound())

        task.qaClarifications += round(task, 1, answered = true)
        task.qaClarifications += round(task, 2, answered = true)
        assertEquals(3, task.nextClarificationRound())
    }

    @Test
    fun `the open clarification is the latest unanswered one`() {
        val task = DeliveryTask(issueKey = "ACME-8", phase = DeliveryPhase.PREPARATION)
        assertNull(task.openClarification())

        task.qaClarifications += round(task, 1, answered = true)
        task.qaClarifications += round(task, 2, answered = false)
        assertEquals(2, task.openClarification()?.round)
    }

    @Test
    fun `clearQaHandover forgets the hand-over, the tester and every round`() {
        val task = DeliveryTask(issueKey = "ACME-9", phase = DeliveryPhase.TESTING)
        task.qaHandedOverAt = Instant.now()
        task.qaTester = "Jane QA"
        task.qaClarifications += round(task, 1, answered = false)
        task.qaAgentResolution = "NEED_HUMAN"
        task.qaAgentResolutionPhase = DeliveryPhase.TESTING

        assertTrue(task.clearQaHandover())

        assertNull(task.qaHandedOverAt)
        assertNull(task.qaTester)
        assertTrue(task.qaClarifications.isEmpty())
        assertNull(task.qaAgentResolution)
        assertNull(task.qaAgentResolutionPhase)
        assertFalse(task.clearQaHandover(), "nothing left to clear")
    }
}
