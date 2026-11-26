package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What entering a phase means: the status it lands in, whose approval it needs, and which clocks start.
 * PREPARATION is stamped by Start QA (QaDeployService), so entering it must leave it unstamped; the other
 * two have no such event and would show "—" for the whole phase without a stamp here.
 */
class QaPhaseAdvanceTest {
    private val taskId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun task(phase: DeliveryPhase): DeliveryTask = DeliveryTask(issueKey = "ACME-1", phase = phase)

    @Test
    fun `every QA phase is entered waiting for a person`() {
        assertEquals(PhaseStatus.WAITING_APPROVAL, DeliveryService.statusOnEntering(DeliveryPhase.PREPARATION))
        assertEquals(PhaseStatus.WAITING_APPROVAL, DeliveryService.statusOnEntering(DeliveryPhase.TESTING))
        assertEquals(PhaseStatus.WAITING_APPROVAL, DeliveryService.statusOnEntering(DeliveryPhase.TEST_RESULT))
    }

    @Test
    fun `an agent phase is entered pending and DONE completed`() {
        assertEquals(PhaseStatus.PENDING, DeliveryService.statusOnEntering(DeliveryPhase.IMPLEMENT))
        assertEquals(PhaseStatus.COMPLETED, DeliveryService.statusOnEntering(DeliveryPhase.DONE))
    }

    @Test
    fun `the QA permission gate covers all three phases`() {
        assertTrue(DeliveryService.qaApprovalGateApplies(DeliveryPhase.PREPARATION, humanApprover = true))
        assertTrue(DeliveryService.qaApprovalGateApplies(DeliveryPhase.TESTING, humanApprover = true))
        assertTrue(DeliveryService.qaApprovalGateApplies(DeliveryPhase.TEST_RESULT, humanApprover = true))
        assertFalse(DeliveryService.qaApprovalGateApplies(DeliveryPhase.REVIEW, humanApprover = true))
    }

    @Test
    fun `the gate does not apply to an agent's own approval`() {
        // approveQaOnAgentPass answers to the setting an admin turned on, not to the roles of the machine.
        assertFalse(DeliveryService.qaApprovalGateApplies(DeliveryPhase.TESTING, humanApprover = false))
    }

    @Test
    fun `entering Testing and Test result stamps their clocks`() {
        val toTesting = task(DeliveryPhase.PREPARATION)
        DeliveryService.stampHumanPhaseStart(toTesting, taskId, DeliveryPhase.TESTING)
        assertNotNull(toTesting.phaseTimings.find { it.phase == DeliveryPhase.TESTING }?.startedAt)

        val toResult = task(DeliveryPhase.TESTING)
        DeliveryService.stampHumanPhaseStart(toResult, taskId, DeliveryPhase.TEST_RESULT)
        assertNotNull(toResult.phaseTimings.find { it.phase == DeliveryPhase.TEST_RESULT }?.startedAt)
    }

    @Test
    fun `entering Preparation leaves its clock to Start QA`() {
        val t = task(DeliveryPhase.REVIEW)
        DeliveryService.stampHumanPhaseStart(t, taskId, DeliveryPhase.PREPARATION)
        assertNull(t.phaseTimings.find { it.phase == DeliveryPhase.PREPARATION }?.startedAt)
    }

    @Test
    fun `a phase already stamped is not restamped`() {
        val t = task(DeliveryPhase.PREPARATION)
        val earlier = Instant.parse("2026-01-01T00:00:00Z")
        t.phaseTimings.add(DeliveryPhaseTiming(taskId = taskId, phase = DeliveryPhase.TESTING, startedAt = earlier))
        DeliveryService.stampHumanPhaseStart(t, taskId, DeliveryPhase.TESTING)
        assertEquals(earlier, t.phaseTimings.find { it.phase == DeliveryPhase.TESTING }?.startedAt)
    }

    @Test
    fun `a non-QA phase is left to its session`() {
        val t = task(DeliveryPhase.PLAN)
        DeliveryService.stampHumanPhaseStart(t, taskId, DeliveryPhase.IMPLEMENT)
        assertEquals(0, t.phaseTimings.size)
    }
}
