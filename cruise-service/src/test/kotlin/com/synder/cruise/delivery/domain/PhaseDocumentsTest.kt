package com.synder.cruise.delivery.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The map is load-bearing in two directions: it is where a phase's document is written, and it is the
 * only list the card's Documents tab will show. A phase missing from it produces a document nobody in the
 * portal can read — which is exactly what happened to the QA agent's reports.
 */
class PhaseDocumentsTest {
    @Test
    fun `every phase that does work leaves a document`() {
        val undocumented = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE && PhaseDocuments.of(it) == null }

        assertEquals(emptyList<DeliveryPhase>(), undocumented, "a phase with no document is invisible in the Documents tab")
    }

    @Test
    fun `DONE produces nothing`() {
        assertNull(PhaseDocuments.of(DeliveryPhase.DONE), "it is a terminal state, not a phase of work")
    }

    @Test
    fun `the QA phases name one document each`() {
        assertEquals("qa-preparation.md", PhaseDocuments.of(DeliveryPhase.PREPARATION))
        assertEquals("qa-results.md", PhaseDocuments.of(DeliveryPhase.TESTING))
        assertEquals("qa-test-result.md", PhaseDocuments.of(DeliveryPhase.TEST_RESULT))
    }

    @Test
    fun `no two phases share a file name`() {
        // They live in one directory per issue, so a shared name would have one phase overwrite another.
        val names = PhaseDocuments.byPhase.values

        assertEquals(names.size, names.toSet().size, "docs/{issueKey} holds one file per phase")
    }

    @Test
    fun `the map is in pipeline order, which is the order the tab lists documents in`() {
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }, PhaseDocuments.byPhase.keys.toList())
    }

    /**
     * The section list has two readers now: the phase prompt a local session gets, and the work order an
     * external analyst agent gets. Both must ask for the same document, which is why the list lives here.
     */
    @Test
    fun `every analysis phase declares the sections its document is made of`() {
        PhaseGroup.ANALYSIS.phases.forEach { phase ->
            assertTrue(PhaseDocuments.sectionsOf(phase).isNotEmpty(), "$phase has no document shape")
        }
    }

    @Test
    fun `the phases that write prose about their own work declare none`() {
        assertEquals(emptyList<String>(), PhaseDocuments.sectionsOf(DeliveryPhase.IMPLEMENT))
        assertEquals(emptyList<String>(), PhaseDocuments.sectionsOf(DeliveryPhase.TESTING))
    }

    @Test
    fun `the headings render as one markdown heading per line`() {
        assertEquals(
            "# Overview\n# Affected Components",
            PhaseDocuments
                .sectionHeadings(DeliveryPhase.RESEARCH)
                .lines()
                .take(2)
                .joinToString("\n"),
        )
    }
}
