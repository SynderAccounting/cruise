package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Both kinds of human guidance a run can carry. They used to share one block, so a chat brief — the
 * input for a phase that has not run yet — arrived as "your previous output needs revision", asking the
 * agent to revise work that does not exist.
 */
class PhasePromptBuilderGuidanceTest {
    private fun task() =
        DeliveryTask(issueKey = "ACME-77", phase = DeliveryPhase.PLAN, summary = "Cache the invoice report").apply {
            phases = "PLAN,IMPLEMENT,REVIEW"
        }

    private fun target() = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "ACME-77-AI-cache")

    private fun prompt(guidance: PhaseGuidance?) =
        PhasePromptBuilder.buildPrompt(task = task(), target = target(), guidance = guidance, commitDocuments = true)

    @Test
    fun `a change request keeps the rework wording it always had`() {
        val p = prompt(PhaseGuidance("The totals are wrong", PhaseGuidance.Kind.CHANGES))

        assertThat(p).contains("USER FEEDBACK — rework requested")
        assertThat(p).contains("Your previous output for the PLAN phase was reviewed and needs revision.")
        assertThat(p).contains("The totals are wrong")
    }

    @Test
    fun `a chat brief is handed over as input, not as a rework`() {
        val p = prompt(PhaseGuidance("Cache the report per company, invalidate on invoice change", PhaseGuidance.Kind.BRIEF))

        assertThat(p).contains("Cache the report per company, invalidate on invoice change")
        assertThat(p).doesNotContain("rework requested")
        assertThat(p).doesNotContain("needs revision")
    }

    /** The brief is a decision already taken — the agent must not quietly design something else. */
    @Test
    fun `the brief block says the brief outranks the agent's own guesses`() {
        val p = prompt(PhaseGuidance("Cache per company", PhaseGuidance.Kind.BRIEF))

        assertThat(p).contains("CHAT BRIEF")
        assertThat(p.lowercase()).contains("takes precedence")
    }

    /**
     * A brief is always multi-line. Interpolated inside a `trimIndent()` template its column-0 lines make the
     * common indent zero, and every surrounding line keeps the template's own leading spaces — which a
     * markdown reader then treats as a code block.
     */
    @Test
    fun `a multi-line brief leaves the block around it flush left`() {
        val brief = "Goal: cache the report.\n\nSteps:\n- key by company\n- invalidate when an invoice changes"

        val p = prompt(PhaseGuidance(brief, PhaseGuidance.Kind.BRIEF))

        assertThat(p).contains("\nCHAT BRIEF — the input for this phase\n")
        assertThat(p).doesNotContain("    CHAT BRIEF")
        assertThat(p).contains("- key by company")
    }

    @Test
    fun `a multi-line change request leaves the block around it flush left`() {
        val p = prompt(PhaseGuidance("The totals are wrong.\n\nAlso the export is missing refunds.", PhaseGuidance.Kind.CHANGES))

        assertThat(p).contains("\nUSER FEEDBACK — rework requested\n")
        assertThat(p).doesNotContain("    USER FEEDBACK")
    }

    @Test
    fun `a run with no guidance carries neither block`() {
        val p = prompt(null)

        assertThat(p).doesNotContain("USER FEEDBACK")
        assertThat(p).doesNotContain("CHAT BRIEF")
    }
}
