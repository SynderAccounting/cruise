package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JiraPhaseGapTest {
    private val statusMap =
        mapOf(
            "workStart" to "In Progress",
            "implementDone" to "Ready for Review",
            "reviewReady" to "QUEUED FOR TEST",
            "done" to "MERGE TO PROD",
        )

    private fun task(
        phase: DeliveryPhase,
        jiraStatus: String?,
    ): DeliveryTask =
        DeliveryTask(
            issueKey = "ACME-1",
            phase = phase,
            phaseStatus = PhaseStatus.WAITING_APPROVAL,
        ).also { it.jiraStatus = jiraStatus }

    @Test
    fun `Ready for Review while the portal waits in IMPLEMENT is the case the card has to explain`() {
        assertEquals("Ready for Review", JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "Ready for Review"), statusMap))
    }

    @Test
    fun `once the portal reaches REVIEW the two agree`() {
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.REVIEW, "Ready for Review"), statusMap))
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.PREPARATION, "Ready for Review"), statusMap))
    }

    @Test
    fun `a status the portal never moves to says nothing about the phase`() {
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "In Progress"), statusMap))
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.RESEARCH, "Some Custom Status"), statusMap))
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, null), statusMap))
    }

    @Test
    fun `every later status counts, not only the next one`() {
        assertEquals("QUEUED FOR TEST", JiraPhaseGap.aheadStatus(task(DeliveryPhase.PLAN, "QUEUED FOR TEST"), statusMap))
        assertEquals("MERGE TO PROD", JiraPhaseGap.aheadStatus(task(DeliveryPhase.PREPARATION, "MERGE TO PROD"), statusMap))
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.DONE, "MERGE TO PROD"), statusMap))
    }

    @Test
    fun `the comparison follows the configured status names, not the built-in ones`() {
        val renamed = mapOf("implementDone" to "Code Review")
        assertEquals("Code Review", JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "Code Review"), renamed))
        assertNull(JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "Ready for Review"), renamed))
    }

    @Test
    fun `Jira spelling differences do not hide the gap`() {
        assertEquals("ready for review", JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "ready for review"), statusMap))
        assertEquals("Ready for Review", JiraPhaseGap.aheadStatus(task(DeliveryPhase.IMPLEMENT, "  Ready for Review  "), statusMap))
    }
}
