package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * "Run tests in agent sessions": off, no session writes or runs a test — the build and the linter are the whole
 * verification and CircleCI runs the tests. The CI-fix session is the exception, since fixing the tests CI
 * reported is its entire job. On is the prompt as it has always been.
 */
class PhasePromptBuilderSessionTestsTest {
    private val noTestsMarker = "TESTS ARE LEFT TO CI (MANDATORY)"

    @Test
    fun `with tests on the policies are exactly the ones every code session already carried`() {
        assertThat(PhasePromptBuilder.codeSessionPolicies(runTests = true, documentsOnBranch = true)).doesNotContain("TESTS ARE LEFT TO CI")
        assertThat(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true))
            .startsWith(PhasePromptBuilder.codeSessionPolicies(runTests = true, documentsOnBranch = true))
            .contains(noTestsMarker)
    }

    @Test
    fun `IMPLEMENT with tests on keeps the red-green steps and no CI note`() {
        val prompt = implement(runTests = true)

        assertThat(prompt).contains("2. Generate tests from Acceptance Criteria (annotate with AC reference)")
        assertThat(prompt).contains("3. Run tests → they MUST FAIL (RED phase)")
        assertThat(prompt).contains("5. Run tests → fix until all pass (GREEN phase)")
        assertThat(prompt).contains("If tests fail OR linting fails → fix → re-run → repeat until GREEN")
        assertThat(prompt).contains("# Verification Results (test results, linter output)")
        assertThat(prompt).contains("Use Test-Driven Development (TDD): write tests FIRST, then implement")
        assertThat(prompt).doesNotContain(noTestsMarker)
    }

    @Test
    fun `IMPLEMENT with tests off builds and lints instead, and says the tests are CI's`() {
        val prompt = implement(runTests = false)

        assertThat(prompt).doesNotContain("Generate tests from Acceptance Criteria")
        assertThat(prompt).doesNotContain("RED phase")
        assertThat(prompt).doesNotContain("GREEN phase")
        assertThat(prompt).contains("3. Build what you changed → fix until it compiles")
        assertThat(prompt).contains("4. Run linter → fix any issues")
        assertThat(prompt).contains("If the build OR linting fails → fix → re-run → repeat until both are clean")
        assertThat(prompt).contains("# Verification Results (build and linter output — tests are not run in this session; CI runs them)")
        assertThat(prompt).endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true))
    }

    /** No test gets written at all, so a "write the tests first" rule has nothing to apply to. */
    @Test
    fun `IMPLEMENT with tests off drops the TDD rule even when TDD is required`() {
        assertThat(implement(runTests = false, tddRequired = true)).doesNotContain("Test-Driven Development")
    }

    @Test
    fun `a phase's skills stop offering the test-driven ones when tests are off`() {
        val on = implement(runTests = true, skillsOn = true)
        val off = implement(runTests = false, skillsOn = true)

        assertThat(on).contains("`qa`").contains("`test-driven-development`")
        assertThat(off).doesNotContain("`qa`").doesNotContain("`test-driven-development`")
        // The rest of the phase's list is untouched.
        assertThat(off).contains("`careful`")
    }

    @Test
    fun `the REVIEW opening session runs the build and linter instead of the tests when tests are off`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "Some summary", phase = DeliveryPhase.REVIEW)
        val on = PhasePromptBuilder.buildPrompt(task = task, target = target(task), runTests = true, commitDocuments = true)
        val off = PhasePromptBuilder.buildPrompt(task = task, target = target(task), runTests = false, commitDocuments = true)

        assertThat(on).contains("If you agree → fix the code, run tests, commit, push").doesNotContain(noTestsMarker)
        assertThat(off).contains("If you agree → fix the code, run the build and the linter, commit, push")
        assertThat(off).doesNotContain("fix the code, run tests")
        assertThat(off).endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true))
    }

    /** Research never writes code, so it has no tests to skip; the switch must not reach the analysis phases. */
    @Test
    fun `an analysis phase is the same prompt either way`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "Some summary", phase = DeliveryPhase.RESEARCH)

        assertThat(PhasePromptBuilder.buildPrompt(task = task, target = target(task), runTests = false, commitDocuments = true))
            .isEqualTo(PhasePromptBuilder.buildPrompt(task = task, target = target(task), runTests = true, commitDocuments = true))
    }

    @Test
    fun `an acceptance-bug fix with tests on starts from a failing test`() {
        val prompt = bugFix(runTests = true)

        assertThat(prompt).contains("3. Reproduce the bug, write a failing test that captures it, then fix until the test passes.")
        assertThat(prompt).contains("`## The fix`, `## Tests added`, `## Risk & impact`")
        assertThat(prompt).contains("(code, the failing-then-passing test, and the fix report)")
        assertThat(prompt).doesNotContain(noTestsMarker)
    }

    @Test
    fun `an acceptance-bug fix with tests off reproduces by reading and leaves the tests to CI`() {
        val prompt = bugFix(runTests = false)

        assertThat(prompt).doesNotContain("write a failing test")
        assertThat(prompt).contains("3. Reproduce the bug by reading the code path it describes, then fix it.")
        assertThat(prompt).contains("`## The fix`, `## Verification`, `## Risk & impact`")
        assertThat(prompt).doesNotContain("## Tests added")
        assertThat(prompt).contains("Then build what you changed and run the linter, fix what they report")
        assertThat(prompt).endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true))
    }

    /** With the branch off the storage targets, docs/{bug}/ is excluded and the portal files the report itself. */
    @Test
    fun `a fix whose report is not committed leaves it where it was written, with tests on`() {
        val prompt = bugFix(runTests = true, commitFixReport = false)

        assertThat(prompt).contains("4. Write the fix report to `docs/ACME-1235/fix-report.md`")
        assertThat(prompt).contains("commit the code and the failing-then-passing test together.")
        assertThat(prompt).contains("Do NOT commit the fix report and do NOT `git add` it")
        assertThat(prompt).contains("docs/ACME-1235/ is ignored in this working copy")
        assertThat(prompt).doesNotContain("and the fix report)")
    }

    @Test
    fun `a fix whose report is not committed leaves it where it was written, with tests off`() {
        val prompt = bugFix(runTests = false, commitFixReport = false)

        assertThat(prompt).contains("Then build what you changed and run the linter, fix what they report, and commit the code.")
        assertThat(prompt).contains("Do NOT commit the fix report and do NOT `git add` it")
        assertThat(prompt).doesNotContain("(the code and the fix report)")
    }

    @Test
    fun `a fix whose report rides the branch is asked to commit it, as before`() {
        assertThat(bugFix(runTests = true)).contains("(code, the failing-then-passing test, and the fix report)")
        assertThat(bugFix(runTests = false)).contains("(the code and the fix report)")
        assertThat(bugFix(runTests = true)).doesNotContain("Do NOT commit the fix report")
    }

    @Test
    fun `a bug-fix review round with tests off builds and lints instead of running the tests`() {
        val on = PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", runTests = true, documentsOnBranch = true)
        val off = PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", runTests = false, documentsOnBranch = true)

        assertThat(on).contains("fix the code, run tests + linter until green,").doesNotContain(noTestsMarker)
        assertThat(off).contains("fix the code, build what you changed and run the linter until both are clean,")
        assertThat(off).doesNotContain("run tests + linter")
        assertThat(off).endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true))
    }

    /** Fixing a red build means running exactly the tests CI reported — the switch must never reach it. */
    @Test
    fun `the CI-fix session never carries the no-tests rule`() {
        assertThat(PhasePromptBuilder.buildCiFixPrompt("backend", "ACME-2-AI-fix", null, documentsOnBranch = true))
            .doesNotContain(noTestsMarker)
            .contains("run the relevant checks LOCALLY")
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    private fun implement(
        runTests: Boolean,
        tddRequired: Boolean = true,
        skillsOn: Boolean = false,
    ): String {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "Some summary", phase = DeliveryPhase.IMPLEMENT)
        return PhasePromptBuilder.buildPrompt(
            task = task,
            target = target(task),
            skillsOn = skillsOn,
            phaseSkills = PhasePromptGoldenTest.SKILLS.filter { it.phase == DeliveryPhase.IMPLEMENT },
            tddRequired = tddRequired,
            runTests = runTests,
            commitDocuments = true,
        )
    }

    private fun bugFix(
        runTests: Boolean,
        commitFixReport: Boolean = true,
    ): String =
        PhasePromptBuilder.buildBugFixPrompt(
            bugKey = "ACME-1235",
            bugSummary = "Export crashes on empty list",
            bugDescription = null,
            taskBranch = "ACME-1234-AI-export",
            repos = listOf("backend"),
            fixBranch = "ACME-1235-AI-export-crash",
            reviewersFrontend = "",
            runTests = runTests,
            commitFixReport = commitFixReport,
        )

    private fun target(task: DeliveryTask): DeliveryRepoTarget =
        DeliveryRepoTarget(taskId = task.id ?: UUID.randomUUID(), repo = "backend", branch = "feature-branch")
}
