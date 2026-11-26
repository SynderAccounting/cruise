package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The Merge conflicts session brings the base branch into a task branch with the base winning every conflict. What it
 * must never do matters as much as what it does: no rebase, no force-push, no second pull request.
 */
class PhasePromptBuilderMergeConflictsTest {
    private fun prompt(runTests: Boolean = true) =
        PhasePromptBuilder.buildMergeConflictsPrompt(
            issueKey = "ACME-1",
            repo = "core",
            branch = "ACME-1-AI-x",
            baseBranch = "production",
            runTests = runTests,
            documentsOnBranch = true,
        )

    @Test
    fun `the base branch is merged in, never rebased or force-pushed`() {
        assertThat(prompt()).contains("git merge origin/production", "NEVER rebase", "NEVER force-push")
    }

    @Test
    fun `the base branch wins every conflict`() {
        assertThat(prompt()).contains(
            "production as the source of truth",
            "keep everything production changed",
            "keep production's version",
        )
    }

    @Test
    fun `the task's own change is shown to the session before the merge`() {
        assertThat(prompt()).contains("ACME-1", "git log --oneline origin/production..HEAD", "git diff origin/production...HEAD")
    }

    @Test
    fun `the branch is brought up to date first, and a rejected push is pulled again, never forced`() {
        val text = prompt()
        assertThat(text).contains("git pull --no-rebase origin ACME-1-AI-x")
        assertThat(text.indexOf("git pull --no-rebase origin ACME-1-AI-x")).isLessThan(text.indexOf("git merge origin/production"))
        assertThat(text).contains("If the push is rejected")
    }

    @Test
    fun `the merge is concluded without an editor - there is no terminal to type into`() {
        assertThat(prompt()).contains("git commit --no-edit")
    }

    @Test
    fun `the task's change stays wherever it does not undo the base`() {
        assertThat(prompt()).contains("without undoing what production changed")
    }

    @Test
    fun `the session stays on the task branch and pushes to the same pull request`() {
        assertThat(prompt()).contains("STAY on it", "git push origin ACME-1-AI-x", "do NOT open another one", "do NOT request reviewers")
    }

    @Test
    fun `the reviewer is told what of the task was dropped`() {
        assertThat(prompt()).contains("End with a summary")
    }

    @Test
    fun `tests follow the session setting`() {
        assertThat(prompt(runTests = false)).contains("TESTS ARE LEFT TO CI")
        assertThat(prompt(runTests = true)).doesNotContain("TESTS ARE LEFT TO CI")
    }
}
