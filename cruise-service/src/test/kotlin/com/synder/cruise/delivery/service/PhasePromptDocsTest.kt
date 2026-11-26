package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A prompt has to agree with the repository it will run in. When the branch is not a storage target
 * `docs/{key}` is locally excluded, so every "commit the file" line is an instruction git will refuse — and
 * the one thing an agent must not be told is to run a command that cannot work.
 */
class PhasePromptDocsTest {
    @Test
    fun `an analysis prompt asks for a commit only while documents still live on the branch`() {
        assertThat(prompt(DeliveryPhase.RESEARCH, commitDocuments = true))
            .contains("commit it locally to the branch")
        assertThat(prompt(DeliveryPhase.RESEARCH, commitDocuments = false))
            .doesNotContain("commit it locally to the branch")
            .contains("Do NOT commit it")

        assertThat(prompt(DeliveryPhase.DESIGN, commitDocuments = true)).contains("commit locally with message")
        assertThat(prompt(DeliveryPhase.DESIGN, commitDocuments = false)).doesNotContain("commit locally with message")

        assertThat(prompt(DeliveryPhase.PLAN, commitDocuments = true)).contains("Commit with message")
        assertThat(prompt(DeliveryPhase.PLAN, commitDocuments = false)).doesNotContain("Commit with message")
    }

    @Test
    fun `the no-change outcome files its note instead of committing it`() {
        assertThat(prompt(DeliveryPhase.IMPLEMENT, commitDocuments = true)).contains("commit it locally,")
        assertThat(prompt(DeliveryPhase.IMPLEMENT, commitDocuments = false)).doesNotContain("commit it locally,")
    }

    /**
     * The normal outcome of IMPLEMENT said "create docs/…/implement.md" and "commit all changes" whatever the project's
     * Files setting was: an agent took the document for part of the commit and forced the ignored file onto the branch.
     */
    @Test
    fun `IMPLEMENT's own steps commit the document only while documents live on the branch`() {
        val onBranch = prompt(DeliveryPhase.IMPLEMENT, commitDocuments = true)
        val inPortal = prompt(DeliveryPhase.IMPLEMENT, commitDocuments = false)

        assertThat(onBranch)
            .contains("8. Commit all changes", "Commit it to the branch with your work, before the push.", "- all changes are committed,")
            .doesNotContain("not with `-f`")
        assertThat(inPortal)
            .contains(
                "8. Commit your code changes — nothing under docs/CRUISE-1/ (see OUTPUT)",
                "Do NOT commit it and do NOT `git add` it — not with `-f` either: the portal files the document itself",
                "- your code changes are committed — docs/CRUISE-1/implement.md is not: the portal files it,",
            ).doesNotContain("Commit all changes", "- all changes are committed,", "Commit it to the branch with your work")
    }

    /** Every session that commits is told where the task's documents are kept — by the setting, in one of two blocks. */
    @Test
    fun `every code session says where the task's documents are kept, as the setting has it`() {
        val kept = "THE TASK'S DOCUMENTS — KEPT BY THE PORTAL, NOT ON THE BRANCH (MANDATORY)"
        val committed = "THE TASK'S DOCUMENTS — KEPT ON THE BRANCH"
        for (onBranch in listOf(true, false)) {
            val prompts =
                listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW).associate {
                    it.name to
                        prompt(it, commitDocuments = onBranch)
                } +
                    mapOf(
                        "bug fix" to
                            PhasePromptBuilder.buildBugFixPrompt(
                                bugKey = "CRUISE-2",
                                bugSummary = "s",
                                bugDescription = null,
                                taskBranch = "CRUISE-1-AI-s",
                                repos = listOf("core"),
                                fixBranch = "CRUISE-2-AI-fix",
                                reviewersFrontend = "",
                                commitFixReport = onBranch,
                            ),
                        "bug-fix review" to PhasePromptBuilder.buildBugFixReviewPrompt("core", "CRUISE-2-AI-fix", documentsOnBranch = onBranch),
                        "CI fix" to PhasePromptBuilder.buildCiFixPrompt("core", "CRUISE-1-AI-s", null, documentsOnBranch = onBranch),
                        "merge conflicts" to
                            PhasePromptBuilder.buildMergeConflictsPrompt(
                                "CRUISE-1",
                                "core",
                                "CRUISE-1-AI-s",
                                "main",
                                runTests = true,
                                documentsOnBranch = onBranch,
                            ),
                        "policies" to PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = onBranch),
                    )
            prompts.forEach { (name, text) ->
                assertThat(text).describedAs("$name, documents on the branch: $onBranch").contains(if (onBranch) committed else kept)
                assertThat(text).describedAs("$name, documents on the branch: $onBranch").doesNotContain(if (onBranch) kept else committed)
            }
        }
        // What the rule forbids, and what it leaves alone: the repository's own pages under docs/ are code.
        assertThat(PhasePromptBuilder.codeSessionPolicies(runTests = true, documentsOnBranch = false))
            .contains("NEVER `git add` or commit a file in them: not with `-f`", "the repository's own pages", "docs/<ISSUE-KEY>/")
    }

    @Test
    fun `a resumed session is not told its documents are on the branch`() {
        val resumed = prompt(DeliveryPhase.RESEARCH, commitDocuments = false, continueMode = true)

        assertThat(resumed).contains("CONTINUE")
        assertThat(resumed).doesNotContain("is ALREADY on the branch: commits, the docs/CRUISE-1/ files")
    }

    private fun prompt(
        phase: DeliveryPhase,
        commitDocuments: Boolean,
        continueMode: Boolean = false,
    ): String {
        val task = DeliveryTask(issueKey = "CRUISE-1", summary = "s", phase = phase)
        task.phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW"
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "CRUISE-1-AI-s")
        task.repoTargets.add(target)
        return PhasePromptBuilder.buildPrompt(
            task = task,
            target = target,
            continueMode = continueMode,
            commitDocuments = commitDocuments,
        )
    }
}
