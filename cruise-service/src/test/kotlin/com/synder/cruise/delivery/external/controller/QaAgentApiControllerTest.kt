package com.synder.cruise.delivery.external.controller

import com.synder.cruise.delivery.domain.DeliveryPhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/**
 * The `{phase}` segment of a QA report. It is parsed by hand rather than bound by Spring so that a bad
 * value answers a readable 400 instead of the bare 500 a failed enum bind produces.
 */
class QaAgentApiControllerTest {
    @Test
    fun `each QA phase is accepted by its own name`() {
        assertEquals(DeliveryPhase.PREPARATION, QaAgentApiController.qaPhaseOf("PREPARATION"))
        assertEquals(DeliveryPhase.TESTING, QaAgentApiController.qaPhaseOf("TESTING"))
        assertEquals(DeliveryPhase.TEST_RESULT, QaAgentApiController.qaPhaseOf("TEST_RESULT"))
    }

    @Test
    fun `the form a URL carries comfortably is the same phase`() {
        assertEquals(DeliveryPhase.TEST_RESULT, QaAgentApiController.qaPhaseOf("test-result"))
        assertEquals(DeliveryPhase.TEST_RESULT, QaAgentApiController.qaPhaseOf("test_result"))
        assertEquals(DeliveryPhase.TESTING, QaAgentApiController.qaPhaseOf(" testing "))
    }

    @Test
    fun `a phase outside the QA group is refused, not silently accepted`() {
        val ex = assertThrows(ResponseStatusException::class.java) { QaAgentApiController.qaPhaseOf("IMPLEMENT") }

        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertTrue(ex.reason!!.contains("PREPARATION, TESTING, TEST_RESULT"), "the agent is told what it may send")
    }

    /** A log chunk and a heartbeat name their phase in the body, read as a report's path is — and it is required. */
    @Test
    fun `the phase a log chunk or heartbeat names is required, and read as a report's`() {
        assertEquals(DeliveryPhase.TEST_RESULT, QaAgentApiController.bodyPhaseOf("test-result"))
        assertEquals(DeliveryPhase.TESTING, QaAgentApiController.bodyPhaseOf("TESTING"))

        val missing = assertThrows(ResponseStatusException::class.java) { QaAgentApiController.bodyPhaseOf(null) }
        val blank = assertThrows(ResponseStatusException::class.java) { QaAgentApiController.bodyPhaseOf(" ") }
        val notQa = assertThrows(ResponseStatusException::class.java) { QaAgentApiController.bodyPhaseOf("IMPLEMENT") }

        assertEquals(
            listOf(HttpStatus.BAD_REQUEST, HttpStatus.BAD_REQUEST, HttpStatus.BAD_REQUEST),
            listOf(missing, blank, notQa).map { it.statusCode },
        )
        assertEquals("phase is required — the QA phase you are working on: PREPARATION, TESTING, TEST_RESULT", missing.reason)
    }

    @Test
    fun `an unknown value names itself in the refusal`() {
        val ex = assertThrows(ResponseStatusException::class.java) { QaAgentApiController.qaPhaseOf("qa") }

        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertTrue(ex.reason!!.contains("\"qa\""), "an agent still on the old phase name learns what it sent")
    }
}
