package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplates
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The build rules an agent must obey are a text of the organization's own ([PromptKey.PROJECT_RULES]): which checks gate its
 * CI, which suites a session must not run, what is left to CI. Whatever it wrote reaches every prompt that produces code —
 * the phase's, the bug fix's, its review's and the CI fix's — whole, and no prompt of a phase people drive. An organization
 * that wrote none reads the built-in rules, which name no repository.
 */
class PhasePromptBuilderRepoPolicyTest {
    private val rules =
        listOf(
            "================================================================",
            "TEAM BUILD RULES (MANDATORY)",
            "================================================================",
            "Run `make lint` before every commit: CI gates on it.",
            "NEVER run the integration suite in a session - CI runs it.",
        ).joinToString("\n")

    /** The organization's own rules, over the built-in texts of everything else. */
    private val own = PromptTemplates.BUILT_IN.withDraft(PromptKey.PROJECT_RULES, rules, PromptSource.ORG)

    private fun task(phase: DeliveryPhase) =
        DeliveryTask(issueKey = "ACME-1", summary = "s", phase = phase).apply {
            phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW"
        }

    private fun target() = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "ACME-1-AI-x")

    @Test
    fun `the implement phase carries the organization's rules, whole`() {
        val p = PhasePromptBuilder.buildPrompt(task = task(DeliveryPhase.IMPLEMENT), target = target(), templates = own, commitDocuments = true)

        assertThat(p).contains(rules)
        assertThat(p).doesNotContain("PROJECT BUILD & TEST RULES (MANDATORY)")
    }

    @Test
    fun `the bug-fix, bug-fix-review and CI-fix prompts carry them too`() {
        assertThat(
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "boom",
                bugDescription = null,
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                templates = own,
                commitFixReport = true,
            ),
        ).contains(rules)
        assertThat(
            PhasePromptBuilder.buildBugFixReviewPrompt(repo = "backend", fixBranch = "ACME-2-AI-fix", templates = own, documentsOnBranch = true),
        ).contains(rules)
        assertThat(PhasePromptBuilder.buildCiFixPrompt("backend", "ACME-1-AI-x", null, own, documentsOnBranch = true)).contains(rules)
    }

    /** An organization that wrote no rules reads the built-in ones: its repositories' own documents, and no repository named. */
    @Test
    fun `the built-in project rules send a session to the repository's own documents`() {
        val p = PhasePromptBuilder.buildPrompt(task = task(DeliveryPhase.IMPLEMENT), target = target(), commitDocuments = true)

        assertThat(p).contains("PROJECT BUILD & TEST RULES (MANDATORY)", "README, CONTRIBUTING, llm-context.md")
        // The portal's own rules around them stay.
        assertThat(p).contains("PROJECT GUIDELINES (MANDATORY)", "SCOPE — WHAT YOU MAY CHANGE (MANDATORY)")
    }

    /** QA and DONE run no session at all, so the rules would be pure noise there. */
    @Test
    fun `the human-driven phases carry no build rules`() {
        val p = PhasePromptBuilder.buildPrompt(task = task(DeliveryPhase.TESTING), target = target(), templates = own, commitDocuments = true)

        assertThat(p).doesNotContain(rules)
        assertThat(p).doesNotContain("TEAM BUILD RULES")
    }
}
