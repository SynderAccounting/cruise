package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.prompts.PromptTemplates
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PhasePromptBuilderCiFixTest {
    @Test
    fun `with a digest the agent starts from CI's own verdict`() {
        val p =
            PhasePromptBuilder.buildCiFixPrompt(
                repo = "backend",
                branch = "ACME-9-AI-x",
                ciDetails = "CI FAILURE DETAILS (CircleCI pipeline #812 on ACME-9-AI-x):\n- workflow \"bt\" / job \"unit\": FAILED",
                documentsOnBranch = true,
            )

        assertThat(p).contains("fixing FAILING CI on an open pull request")
        assertThat(p).contains("You are on branch: ACME-9-AI-x — STAY on it")
        assertThat(p).contains("start from these exact failures")
        assertThat(p).contains("CI FAILURE DETAILS (CircleCI pipeline #812")
        // The digest replaces the go-and-look instructions, not the fix/push contract.
        assertThat(p).doesNotContain("gh run view --log-failed")
        assertThat(p).contains("Push to the same branch (ACME-9-AI-x)")
    }

    @Test
    fun `without a digest the agent is sent to look for itself`() {
        val p = PhasePromptBuilder.buildCiFixPrompt(repo = "backend", branch = "ACME-2-AI-fix", ciDetails = null, documentsOnBranch = true)

        assertThat(p).contains("run `gh pr checks`")
        assertThat(p).contains("gh run view --log-failed")
        assertThat(p).contains("Push to the same branch (ACME-2-AI-fix)")
        assertThat(p).doesNotContain("CI FAILURE DETAILS")
    }

    /** The project's build rules ride every code-producing prompt, this one included. */
    @Test
    fun `the project's build rules are appended`() {
        assertThat(PhasePromptBuilder.buildCiFixPrompt("web", "b", null, PromptTemplates.BUILT_IN, documentsOnBranch = true))
            .contains("PROJECT BUILD & TEST RULES (MANDATORY)")
    }
}
