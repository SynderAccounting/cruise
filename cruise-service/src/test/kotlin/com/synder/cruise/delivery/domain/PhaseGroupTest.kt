package com.synder.cruise.delivery.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhaseGroupTest {
    @Test
    fun `every phase but DONE belongs to exactly one group`() {
        val grouped = PhaseGroup.entries.flatMap { it.phases }
        assertEquals(grouped.size, grouped.toSet().size, "a phase appears in two groups")
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }.toSet(), grouped.toSet())
        assertNull(DeliveryPhase.DONE.group)
    }

    @Test
    fun `a group's phases are contiguous in pipeline order`() {
        // The card draws one dashed frame per group around a run of chips; a gap would make that a lie.
        PhaseGroup.entries.forEach { group ->
            val positions = group.phases.map { DeliveryPhase.entries.indexOf(it) }
            assertEquals(positions.sorted(), positions, "${group.name} is not in pipeline order")
            assertEquals(positions.last() - positions.first() + 1, positions.size, "${group.name} has a gap")
        }
    }

    @Test
    fun `the QA group is the three testing phases`() {
        assertEquals(
            listOf(DeliveryPhase.PREPARATION, DeliveryPhase.TESTING, DeliveryPhase.TEST_RESULT),
            PhaseGroup.QA.phases,
        )
        assertTrue(DeliveryPhase.PREPARATION.isQaPhase)
        assertTrue(DeliveryPhase.TESTING.isQaPhase)
        assertTrue(DeliveryPhase.TEST_RESULT.isQaPhase)
        assertTrue(!DeliveryPhase.REVIEW.isQaPhase)
    }
}
