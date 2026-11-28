package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlanDocAnalyzerTest {
    private fun flagged(markdown: String) = PlanDocAnalyzer.hasDecompositionSection(markdown)

    @Test fun `no decomposition heading at all`() {
        assertFalse(
            flagged(
                """
                # Target Files
                - DeliveryService.kt
                # Scope Estimate
                8 files, 300 lines
                """.trimIndent(),
            ),
        )
    }

    @Test fun `the word only in prose, no heading`() {
        assertFalse(
            flagged(
                """
                # Logic Changes
                No decomposition is needed here; the change is a one-liner.
                """.trimIndent(),
            ),
        )
    }

    @Test fun `template heading left empty`() {
        assertFalse(
            flagged(
                """
                # Scope Estimate (files count, estimated lines)
                6 files, 210 lines
                # Decomposition (if guardrail triggered)
                """.trimIndent(),
            ),
        )
    }

    @Test fun `template heading followed by the next section only`() {
        assertFalse(
            flagged(
                """
                # Decomposition (if guardrail triggered)

                # Success Metrics (Definition of Done)
                - unit tests green
                """.trimIndent(),
            ),
        )
    }

    @Test fun `heading with an N slash A body`() {
        assertFalse(flagged("# Decomposition\nN/A\n"))
    }

    @Test fun `heading dismissed with a leading negation`() {
        assertFalse(flagged("# Decomposition\nNot required — scope estimate is 8 files / 300 lines.\n"))
    }

    @Test fun `heading dismissed with the negation later in the sentence`() {
        assertFalse(flagged("## Decomposition\nScope is within limits, so no decomposition is needed.\n"))
    }

    @Test fun `single unstructured sentence in unforeseen wording`() {
        assertFalse(flagged("# Decomposition\nEverything lands in one PR.\n"))
    }

    @Test fun `real decomposition as a bullet list`() {
        assertTrue(
            flagged(
                """
                # Decomposition
                Scope is 34 files / 2100 lines — splitting into vertical slices:
                - ACME-101: repo teardown service
                - ACME-102: queue guard
                # Success Metrics
                """.trimIndent(),
            ),
        )
    }

    @Test fun `real decomposition as sub-headings`() {
        assertTrue(
            flagged(
                """
                # Decomposition
                ## ACME-101 — backend teardown
                Depends on: none. Priority: 1.
                ## ACME-102 — queue guard
                Depends on: ACME-101. Priority: 2.
                """.trimIndent(),
            ),
        )
    }

    @Test fun `real decomposition as a numbered list`() {
        assertTrue(flagged("### Decomposition\n1. Slice one\n2. Slice two\n"))
    }

    @Test fun `real decomposition as a multi-line paragraph`() {
        assertTrue(
            flagged(
                """
                # Decomposition
                The backend touches 41 files, well past the 20-file cap.
                First PR carries the entity plus the migration.
                Second PR wires the controller and the UI.
                """.trimIndent(),
            ),
        )
    }

    @Test fun `a hash comment inside a fenced block does not end the section`() {
        assertTrue(
            flagged(
                """
                # Decomposition
                ```bash
                # run the first slice only
                ./gradlew unitTest --tests '*Teardown*'
                ```
                - ACME-101: first slice
                """.trimIndent(),
            ),
        )
    }

    @Test fun `a deeper heading does not end the section but a same-level one does`() {
        assertFalse(
            flagged(
                """
                ## Decomposition
                N/A
                ## Unit Tests Plan
                - lots
                - of
                - bullets
                """.trimIndent(),
            ),
        )
    }

    @Test fun `html comments do not count as content`() {
        assertFalse(flagged("# Decomposition\n<!-- fill this in if the guardrail fires -->\n"))
    }

    @Test fun `lowercase heading and trailing colon`() {
        assertTrue(flagged("# decomposition:\n- slice one\n- slice two\n"))
    }

    @Test fun `blank document`() {
        assertFalse(flagged(""))
    }
}
