package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.skills.domain.SkillMode
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhasePromptBuilderTest {
    private val tddSentence = "Use Test-Driven Development (TDD): write tests FIRST, then implement"
    private val rulesMarker = "PROJECT BUILD & TEST RULES (MANDATORY)"

    @Test
    fun `IMPLEMENT prompt carries the project's build rules`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), templates = PromptTemplates.BUILT_IN, commitDocuments = true)

        assertTrue(
            prompt.contains(rulesMarker),
            "Expected IMPLEMENT prompt to carry the project's build rules but was:\n$prompt",
        )
    }

    @Test
    fun `the skills block is left out for other engines than Claude`() {
        val task = task(DeliveryPhase.RESEARCH)
        val skills = listOf(PhasePromptGoldenTest.skill(DeliveryPhase.RESEARCH, "investigate", SkillMode.OFFER))
        val claudePrompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                skillsOn = true,
                phaseSkills = skills,
                engineId = EngineId.CLAUDE,
                commitDocuments = true,
            )
        val codexPrompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                skillsOn = true,
                phaseSkills = skills,
                engineId = EngineId.CODEX,
                commitDocuments = true,
            )
        assertTrue(claudePrompt.contains(PhasePromptBuilder.SKILLS_HEADING), "Claude prompt should include the skills block")
        assertFalse(codexPrompt.contains(PhasePromptBuilder.SKILLS_HEADING), "Non-Claude prompt should omit the skills block")
    }

    @Test
    fun `QA prompt omits the project's build rules (no session runs there)`() {
        val task = task(DeliveryPhase.TESTING)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

        assertFalse(
            prompt.contains(rulesMarker),
            "Expected QA prompt to omit the project's build rules but was:\n$prompt",
        )
    }

    @Test
    fun `PLAN prompt with pr-max-files-backend=5 mentions 5 files`() {
        val task = task(DeliveryPhase.PLAN)
        val prompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                prMaxFilesBackend = 5,
                commitDocuments = true,
            )

        assertTrue(
            prompt.contains("5 files"),
            "Expected PLAN prompt to reference the configured backend file cap ('5 files') but was:\n$prompt",
        )
    }

    @Test
    fun `IMPLEMENT prompt with tdd-required=false omits the mandatory TDD sentence`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                tddRequired = false,
                commitDocuments = true,
            )

        assertFalse(
            prompt.contains(tddSentence),
            "Expected IMPLEMENT prompt to omit the mandatory-TDD sentence when tddRequired=false but was:\n$prompt",
        )
    }

    @Test
    fun `IMPLEMENT prompt with tdd-required=true keeps the mandatory TDD sentence`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                tddRequired = true,
                commitDocuments = true,
            )

        assertTrue(
            prompt.contains(tddSentence),
            "Expected IMPLEMENT prompt to keep the mandatory-TDD sentence when tddRequired=true but was:\n$prompt",
        )
    }

    @Test
    fun `IMPLEMENT prompt forbids attaching reviewers — the portal does it at Review`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

        assertTrue(
            prompt.contains("Do NOT request reviewers"),
            "Expected the IMPLEMENT prompt to forbid attaching reviewers but was:\n$prompt",
        )
        // The old step attached them at PR-creation time; the portal owns this now.
        assertFalse(
            prompt.contains("Add reviewers"),
            "Expected the IMPLEMENT prompt to have no 'Add reviewers' step but was:\n$prompt",
        )
    }

    @Test
    fun `IMPLEMENT prompt renders pr-title-format with issueKey substituted`() {
        val task = task(DeliveryPhase.IMPLEMENT, issueKey = "ACME-1")
        val prompt =
            PhasePromptBuilder.buildPrompt(
                task = task,
                target = target(task),
                prTitleFormat = "X {issueKey}",
                commitDocuments = true,
            )

        assertTrue(
            prompt.contains("X ACME-1"),
            "Expected IMPLEMENT prompt to contain the rendered PR title rule 'X ACME-1' but was:\n$prompt",
        )
    }

    @Test
    fun `IMPLEMENT prompt mandates pushing and opening a PR`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)
        assertTrue(prompt.contains("git push -u origin"), "must instruct to push the branch")
        assertTrue(prompt.contains("gh pr create"), "must instruct to open a PR")
        assertTrue(prompt.contains("DONE means"), "must carry mandatory completion criteria")
    }

    @Test
    fun `IMPLEMENT prompt allows a no-change outcome without forcing a PR`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

        assertTrue(prompt.contains("OUTCOME A"), "must still describe the PR outcome:\n$prompt")
        assertTrue(prompt.contains("OUTCOME B"), "must offer the no-change outcome:\n$prompt")
        assertTrue(
            prompt.contains("NO CHANGE NEEDED IN THIS REPO"),
            "must define the no-change marker line:\n$prompt",
        )
    }

    /**
     * The project's own rules bind every session that works on the code, not only Plan and Implement: a bug fix, a CI
     * repair, a round of review fixes, a merge or a QA rework was written without CLAUDE.md and llm-context.md. Once each.
     */
    @Test
    fun `every session that works on the code is sent to the project's guidelines, once`() {
        val phases = listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)
        val prompts =
            phases.associate { phase ->
                phase.name to
                    PhasePromptBuilder.buildPrompt(task = task(phase), target = target(task(phase)), commitDocuments = true)
            } +
                mapOf(
                    "bug fix" to
                        PhasePromptBuilder.buildBugFixPrompt(
                            bugKey = "ACME-2",
                            bugSummary = "boom",
                            bugDescription = null,
                            taskBranch = "ACME-1-AI-x",
                            repos = listOf("backend"),
                            fixBranch = "ACME-2-AI-fix",
                            reviewersFrontend = "",
                            commitFixReport = true,
                        ),
                    "bug-fix review" to PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", documentsOnBranch = true),
                    "CI fix" to PhasePromptBuilder.buildCiFixPrompt("backend", "ACME-1-AI-x", null, documentsOnBranch = true),
                    "merge conflicts" to
                        PhasePromptBuilder.buildMergeConflictsPrompt(
                            "ACME-1",
                            "backend",
                            "ACME-1-AI-x",
                            "production",
                            runTests = true,
                            documentsOnBranch = true,
                        ),
                    // The review-comment and QA rework prompts end with the same policies.
                    "code-session policies" to PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = true),
                )
        prompts.forEach { (name, prompt) ->
            assertEquals(1, Regex("PROJECT GUIDELINES \\(MANDATORY\\)").findAll(prompt).count(), "$name:\n$prompt")
            assertTrue(prompt.contains("- llm-context.md in the project root"), "$name:\n$prompt")
        }
    }

    @Test
    fun `the human-driven phases are sent to no guidelines`() {
        val prompt =
            PhasePromptBuilder.buildPrompt(
                task = task(DeliveryPhase.TESTING),
                target = target(task(DeliveryPhase.TESTING)),
                commitDocuments = true,
            )

        assertFalse(prompt.contains("PROJECT GUIDELINES"), prompt)
    }

    @Test
    fun `every phase prompt sends the agent to llm-context_md right after CLAUDE_md`() {
        listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW).forEach { phase ->
            val task = task(phase)
            val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

            // Most service repositories gitignore CLAUDE.md and commit their LLM context as llm-context.md.
            val positions = listOf("- CLAUDE.md / AGENTS.md / GEMINI.md", "- llm-context.md", "- docs/guidelines/").map(prompt::indexOf)
            assertTrue(
                positions.none { it < 0 } && positions == positions.sorted(),
                "Expected the $phase prompt to list llm-context.md between CLAUDE.md and docs/guidelines/ but was:\n$prompt",
            )
        }
    }

    @Test
    fun `IMPLEMENT prompt ranks its own process above the repository guidelines`() {
        val task = task(DeliveryPhase.IMPLEMENT)
        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

        // llm-context.md sends the agent on to further files, and daily-summary's asks for a draft PR first.
        assertTrue(
            prompt.contains("They govern the code, not the process"),
            "Expected the IMPLEMENT prompt to rank its own process above the repository guidelines but was:\n$prompt",
        )
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    private fun task(
        phase: DeliveryPhase,
        issueKey: String = "ACME-1",
    ): DeliveryTask =
        DeliveryTask(
            issueKey = issueKey,
            summary = "Some summary",
            phase = phase,
        )

    private fun target(
        task: DeliveryTask,
        repo: String = "backend",
    ): DeliveryRepoTarget {
        val id = task.id ?: UUID.randomUUID()
        return DeliveryRepoTarget(taskId = id, repo = repo, branch = "$repo-branch")
    }

    /**
     * The document's sections live in [com.synder.cruise.delivery.domain.PhaseDocuments] so that a
     * local session and an external analyst agent are asked for the same document. They are interpolated
     * into a `trimIndent()` block, where an unindented injection silently indents the whole prompt.
     */
    @Test
    fun `an analysis prompt lists its document's sections, flush left`() {
        listOf(
            DeliveryPhase.RESEARCH to "research.md",
            DeliveryPhase.DESIGN to "design.md",
            DeliveryPhase.PLAN to "plan.md",
        ).forEach { (phase, doc) ->
            val task = task(phase)
            val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target(task), commitDocuments = true)

            // The whole block, verbatim: these sections moved out of the prompt text into PhaseDocuments,
            // and the prompt a local session gets has to be the same text it was before the move.
            val expected =
                "OUTPUT:\nCreate a file docs/ACME-1/$doc with these sections:\n" +
                    PhaseDocuments.sectionsOf(phase).joinToString("") { "# $it\n" }
            assertTrue(prompt.contains(expected), "Expected $phase prompt to contain:\n$expected\nbut was:\n$prompt")
        }
    }
}
