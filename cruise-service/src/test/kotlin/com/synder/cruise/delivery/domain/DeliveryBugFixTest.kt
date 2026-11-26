package com.synder.cruise.delivery.domain

import java.util.UUID
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeliveryBugFixTest {
    private fun bf(s: BugFixStatus) = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = s)

    @Test
    fun `isTerminal is true only for MERGED and FAILED`() {
        assertTrue(bf(BugFixStatus.MERGED).isTerminal())
        assertTrue(bf(BugFixStatus.FAILED).isTerminal())
        assertFalse(bf(BugFixStatus.PENDING).isTerminal())
        assertFalse(bf(BugFixStatus.RUNNING).isTerminal())
        assertFalse(bf(BugFixStatus.MONITORING).isTerminal())
    }
}
