package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.external.service.QaAgentService
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The queue's visibility rule and the per-phase document names — the two pieces of the split that the
 * agent protocol depends on, both pure functions so they need no Spring context.
 */
class QaAgentQueueTest {
    private fun task(
        phase: DeliveryPhase,
        verdictPhase: DeliveryPhase? = null,
    ): DeliveryTask =
        DeliveryTask(issueKey = "ACME-1", phase = phase).also {
            it.qaAgentResolution = verdictPhase?.let { _ -> "PASSED" }
            it.qaAgentResolutionPhase = verdictPhase
        }

    @Test
    fun `a task with no verdict is offered`() {
        assertTrue(QaAgentService.offerable(task(DeliveryPhase.PREPARATION)))
    }

    @Test
    fun `a task already reported on for its current phase is hidden`() {
        assertFalse(QaAgentService.offerable(task(DeliveryPhase.TESTING, verdictPhase = DeliveryPhase.TESTING)))
    }

    @Test
    fun `approving the reported phase brings the task back`() {
        // Reported on Preparation, a human approved it — the agent must see it again to test it.
        assertTrue(QaAgentService.offerable(task(DeliveryPhase.TESTING, verdictPhase = DeliveryPhase.PREPARATION)))
    }

    @Test
    fun `a task outside the QA group is never offered`() {
        assertFalse(QaAgentService.offerable(task(DeliveryPhase.REVIEW)))
        assertFalse(QaAgentService.offerable(task(DeliveryPhase.DONE)))
    }

    @Test
    fun `each QA phase has its own default document`() {
        assertEquals("qa-preparation.md", QaAgentService.defaultDocumentFor(DeliveryPhase.PREPARATION))
        assertEquals("qa-results.md", QaAgentService.defaultDocumentFor(DeliveryPhase.TESTING))
        assertEquals("qa-test-result.md", QaAgentService.defaultDocumentFor(DeliveryPhase.TEST_RESULT))
    }

    @Test
    fun `the queue only offers phases the agent serves`() {
        val tasks = listOf(task(DeliveryPhase.PREPARATION), task(DeliveryPhase.TESTING))
        val servedByTester = setOf("TESTING")
        assertEquals(
            listOf(DeliveryPhase.TESTING),
            tasks.filter { QaAgentService.offerable(it) && it.phase.name in servedByTester }.map { it.phase },
        )
    }

    @Test
    fun `a handed-over task is hidden whatever its verdict says`() {
        // Reported on Preparation and moved to Testing — which would normally bring it back. People own it now.
        val t = task(DeliveryPhase.TESTING, verdictPhase = DeliveryPhase.PREPARATION)
        t.qaHandedOverAt = Instant.now()

        assertFalse(QaAgentService.offerable(t))
    }
}
