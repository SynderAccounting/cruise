@file:Suppress("ktlint:standard:max-line-length") // prompt text contains intentionally long lines

package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.ExpertSkillDto
import com.synder.cruise.delivery.prompts.Placeholders
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

object PhasePromptBuilder {
    /**
     * [prompt] of a task made in Cruise, which has no Jira issue: the templates' "for Jira issue KEY" and the input block name it as what it is.
     */
    fun forCruiseTask(prompt: String): String =
        prompt
            .replace("for Jira issue ", "for Cruise task ")
            .replace("JIRA ISSUE: ", "CRUISE TASK (no Jira issue): ")

    /**
     * [prompt] of a GitHub task: it is GitHub issue [ref] with no Jira issue; the input block's notes say where its text was read.
     */
    fun forGitHubTask(
        prompt: String,
        ref: String,
    ): String =
        prompt
            .replace("for Jira issue ", "for GitHub task ")
            .replace("JIRA ISSUE: ", "GITHUB ISSUE $ref (no Jira issue) — TASK: ")

    /**
     * Phases whose prompt renders the Jira context block; the single source of truth for rendering and for spending a Jira request.
     */
    fun usesJiraContext(phase: DeliveryPhase): Boolean =
        phase in setOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)

    /**
     * The project's own rules (CLAUDE.md, llm-context.md, guideline folders) for every session that works on the code. First of
     * [codeSessionPolicies]: the project's word on the code, before the portal's on the process.
     */
    private val PROJECT_GUIDELINES_POLICY =
        """


        ================================================================
        PROJECT GUIDELINES (MANDATORY)
        ================================================================
        Before you start, read and follow ALL guidelines from these
        locations (if they exist):
        - CLAUDE.md / AGENTS.md / GEMINI.md in the project root (whichever exists)
        - llm-context.md in the project root — next in importance after the
          files above; read it even when CLAUDE.md exists, together with every
          file it tells you to read for the code this work touches
        - docs/guidelines/ directory (all files)
        - backend/docs/guidelines/ or frontend/docs/guidelines/ (if monorepo)
        These contain project conventions, architecture rules, coding
        standards, and patterns you MUST follow; violations are rejected in
        review. They govern the code, not the process: where one of them
        prescribes a process these instructions also cover (a draft PR first,
        reviewers, which tests to run), these instructions win.
        """.trimIndent()

    /**
     * The boundary of a session's licence to change code: the work it was given, so a reviewer's passing "while you're here" does not
     * widen the diff. Written as "the work this prompt gave you" because it also rides bug fixes and CI repairs, which have no ticket scope.
     */
    private val SCOPE_POLICY =
        """


        ================================================================
        SCOPE — WHAT YOU MAY CHANGE (MANDATORY)
        ================================================================
        Your changes stay inside the work this prompt gave you — that task, that
        bug, that failing build. Nothing else, however tempting.

        - No unrelated improvements. No refactoring the work does not require, no
          renames for taste, no dependency bumps, no new abstractions "for later",
          no tidying of a file you opened for another reason.
        - A real problem outside that boundary: NAME it in your output summary
          (and in your reply, when you are answering a comment) and leave the code
          as it is. Reporting it is the whole job — whether it gets fixed, and in
          which ticket, is a person's decision, not yours.
        - This is NOT licence to skip your own plumbing. Tests for what you
          changed, the linter, a migration your change needs, a test your change
          broke — that IS the work, not scope creep.
        - Formatting: lines you were already editing, fine. Reformatting a file
          you were not, no.
        - A larger diff is not a better one. If you cannot point at the part of
          the task that asked for a change, do not make it.
        """.trimIndent()

    /**
     * Where the task's documents live, for every session that commits ([DocumentStorageTargets.git]). Kept by the portal, a document is
     * ignored in the working copy, which `git add -A` respects and `git add -f` does not; an agent that forced it onto the branch put it in
     * the pull request. So the rule names `-f` and says what the folders are, since a repository's own `docs/` pages are code.
     */
    private val DOCUMENTS_IN_PORTAL_POLICY =
        """


        ================================================================
        THE TASK'S DOCUMENTS — KEPT BY THE PORTAL, NOT ON THE BRANCH (MANDATORY)
        ================================================================
        This project keeps phase documents and fix reports in the portal, not
        in git. The folders docs/<ISSUE-KEY>/ — this task's and its bugs', such
        as docs/PROJ-123/ — are ignored in this working copy on purpose.

        - NEVER `git add` or commit a file in them: not with `-f`, and not by
          changing .gitignore or the exclude list. A refusal from git there is
          the rule working, not an obstacle to get around.
        - Write or update such a file where your instructions say and leave it
          there: the portal files it itself.
        - Everything else is committed as usual — the repository's own pages
          under docs/ included.
        """.trimIndent()

    /** [DOCUMENTS_IN_PORTAL_POLICY]'s other answer: the project keeps the documents on the task's branch. */
    private val DOCUMENTS_ON_BRANCH_POLICY =
        """


        ================================================================
        THE TASK'S DOCUMENTS — KEPT ON THE BRANCH
        ================================================================
        This project keeps phase documents and fix reports on the task's
        branch: a file your instructions have you write or update in
        docs/<ISSUE-KEY>/ is committed with your work.
        """.trimIndent()

    /**
     * How a session weighs a review comment before touching anything; one value used by every prompt that answers comments.
     * Nothing else separates a reviewer's real bug from a review bot's invented edge case, so the portal computes weights
     * (BLOCKING / ADVISORY, human / BOT) per comment and this text says what the session does with them.
     */
    internal val REVIEW_COMMENT_JUDGEMENT =
        """


        ================================================================
        JUDGING REVIEW COMMENTS (MANDATORY)
        ================================================================
        A comment is a reviewer's opinion, not a work order. Weigh each one before
        you touch anything. For every comment below you are told who wrote it
        (human or BOT) and whether that author is BLOCKING the pull request.

        1. Is it asking for anything at all?
           Acknowledgements ("LGTM", "thanks"), FYIs, jokes, status notes,
           confirmations of an earlier fix, reviewers talking to each other — there
           is nothing to change. From a BOT, such a comment gets no reply either:
           "[skipped]" in the summary. From a HUMAN, it still gets one (rule 5). A
           question is never one of these: "any feedback?", "why?", "ping" ask for
           an answer. Never send a "thanks for the comment" back.

        2. Weight. BLOCKING means that author's review is CHANGES_REQUESTED and
           still stands — the pull request does not move until they are satisfied.
           Everything else is ADVISORY: an opinion left in passing.

        3. Then decide. The bar differs:

           BLOCKING, inside the task's scope
             -> the normal thing: agree and fix it, or disagree and say why, with
                code references.

           BLOCKING, outside the task's scope
             -> do NOT quietly widen the task to satisfy it. Reply that it is out of
                scope, say what belongs in a separate ticket, and flag it in your
                summary as needing a person's decision.

           ADVISORY from a human
             -> change code only if all three hold: the problem is real, you can
                point at the code in THIS pull request that has it, and the fix is
                inside the task's scope. Otherwise answer the comment and move on.

           ADVISORY from a BOT
             -> the highest bar. Review bots routinely invent failure modes that
                cannot occur here: a null no caller can pass, a race on a
                single-threaded path, a limit nothing reaches, a migration for data
                that does not exist. Before you change one line, GO AND CHECK the
                code: is there a caller, a path, an input that actually produces
                what the comment describes? If you cannot find one, the comment is
                wrong — answer it with what you checked, and leave the code alone.
                A bot's confidence is not evidence, and a review bot's
                CHANGES_REQUESTED does not bind you.

        4. Never change code merely to close a thread, to look responsive, or
           because arguing feels expensive. An answer IS a complete response.

        5. A HUMAN ALWAYS GETS AN ANSWER — every comment a person wrote, in this
           session, whatever you decided and whatever stopped you:
           - a question, or a follow-up in a thread ("any feedback?"): answer it
             with where that thread's first comment stands now;
           - an acknowledgement: one line on where its thread stands — not thanks;
           - a fix you agreed to but could not commit or push — the build, the
             linter, a rejected push, anything: say what you changed and what
             stopped it. Never hold a reply back for a later push. Nothing comes
             back for it, and the person is left with silence.
        """.trimIndent()

    /**
     * Everything a code-writing session must obey, whatever started it: the project's guidelines, then its rules
     * ([PromptKey.PROJECT_RULES]), then the portal's scope rule. One function so no prompt can miss one of them.
     */
    private fun codeSessionRules(templates: PromptTemplates): String =
        PROJECT_GUIDELINES_POLICY + "\n\n" +
            PromptTemplateRenderer.render(PromptKey.PROJECT_RULES, templates.body(PromptKey.PROJECT_RULES), emptyMap()) +
            SCOPE_POLICY

    /**
     * What "Run tests in agent sessions" off means: no test written or run, build and linter as the whole verification, CircleCI as the
     * place tests run. Appended LAST because it overrides several other policies. It keeps a test a person asked for by name.
     */
    private val NO_LOCAL_TESTS_POLICY =
        """


        ================================================================
        TESTS ARE LEFT TO CI (MANDATORY)
        ================================================================
        This session neither writes nor runs tests — the portal is set that
        way. This OVERRIDES every testing instruction above: TDD, "generate
        tests", red/green steps, "run the tests", the test steps of any plan
        document, the scope rule's "tests for what you changed", the
        repository and frontend rules on which tests to run, and any skill
        you invoke.

        - Do NOT write tests: no new test files, no new test cases, and no
          edits to existing tests.
        - Do NOT run tests: not the suite, not one file, not one case.
        - Verify with the build and the linter only. Compile what you changed
          (the repository rules above still bound how much), run the linter
          and the type-check where the repository has them, and fix what they
          report before you commit.
        - CI runs the tests on the pull request. When they fail there, a
          separate session is started to fix exactly what CI reported — do
          not try to predict that failure here.
        - One exception: a test a PERSON explicitly asks you for — in a review
          comment, or in the request you were given — you write. You still do
          not run it.
        - Wherever you report verification (a phase document, a fix report, a
          summary, a reply), say that tests were not run in this session and
          are left to CI. Never claim that tests pass.
        """.trimIndent()

    /**
     * The rules every code-writing session reads, with the no-tests rule last when [runTests] is off. The CI fix passes [runTests] on
     * whatever the setting says, since its job is the tests CI reported. [documentsOnBranch] is the project's Files setting; every caller
     * states it. [templates] are the project's, for its [PromptKey.PROJECT_RULES].
     */
    internal fun codeSessionPolicies(
        runTests: Boolean,
        documentsOnBranch: Boolean,
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
    ): String =
        codeSessionRules(templates) +
            (if (documentsOnBranch) DOCUMENTS_ON_BRANCH_POLICY else DOCUMENTS_IN_PORTAL_POLICY) +
            (if (runTests) "" else NO_LOCAL_TESTS_POLICY)

    /** The templates a phase's prompt is rendered with: the phase's own and the project's rules; none for QA and DONE. */
    fun templateKeysOf(phase: DeliveryPhase): List<PromptKey> = PromptKey.of(phase)?.let { listOf(it, PromptKey.PROJECT_RULES) }.orEmpty()

    /**
     * Expert skills built around running tests. With tests left to CI they contradict the prompt, and an invoked skill's own
     * instructions tend to win over the prompt's.
     */
    private val TEST_DRIVEN_SKILLS = setOf("/qa", "superpowers:test-driven-development")

    fun buildPrompt(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        jiraContext: JiraContext? = null,
        guidance: PhaseGuidance? = null,
        expertMode: Boolean = false,
        priorTargetWork: String? = null,
        approvalThreshold: Int = 2,
        /** The project's primary repository, listed before the others; empty when none is set. */
        primaryRepo: String = "",
        prMaxFilesBackend: Int = 20,
        prMaxLinesBackend: Int = 1000,
        prMaxFilesFrontend: Int = 50,
        tddRequired: Boolean = true,
        prTitleFormat: String = "{issueKey} [AI]: {description}",
        engineId: String = "anthropic",
        continueMode: Boolean = false,
        /**
         * The task branch is a configured storage target, so the agent commits its document. Otherwise `docs/{issueKey}` is locally excluded,
         * `git add` would be refused, and the portal files the document. No default: it is the project's Files setting.
         */
        commitDocuments: Boolean,
        /** "Run tests in agent sessions": off, code-writing phases leave every test to CI. */
        runTests: Boolean = true,
        /** The snapshot of the task's sources, read besides the Jira excerpt and appended after it; null means the excerpt alone. */
        snapshot: PhaseSnapshot? = null,
        /** The project's templates ([com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService]); the code's own by default. */
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
        /** The GitHub issues the task's pull requests close, `org/repo#123`; none for a task without one. */
        closesIssues: List<String> = emptyList(),
    ): String {
        val issueKey = task.issueKey
        val summary = task.summary ?: "No summary"
        val branch = target.branch
        val repo = target.repo

        val contextBlock =
            when {
                // The snapshot is read WITH the excerpt: the excerpt is the live ticket, the snapshot everything it links to.
                snapshot != null && jiraContext != null ->
                    buildContextBlock(issueKey, summary, jiraContext) + "\n\n" + buildSourcesAddendum(issueKey, snapshot)
                snapshot != null -> buildSourcesBlock(issueKey, summary, snapshot)
                jiraContext != null -> buildContextBlock(issueKey, summary, jiraContext)
                else -> ""
            }
        val multiRepoBlock = buildMultiRepoBlock(task, target, primaryRepo)

        // What every phase template may hold, whichever of them it uses.
        val common =
            mapOf(
                Placeholders.ISSUE_KEY.name to issueKey,
                Placeholders.SUMMARY.name to summary,
                Placeholders.BRANCH.name to branch,
                Placeholders.REPO.name to repo,
                Placeholders.CONTEXT.name to contextBlock,
                Placeholders.PRIOR_DOCUMENTS.name to priorDocsLine(task, issueKey),
            )
        val base =
            when (task.phase) {
                DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN -> buildAnalysisPrompt(task.phase, templates, common, commitDocuments)
                DeliveryPhase.PLAN ->
                    buildAnalysisPrompt(
                        task.phase,
                        templates,
                        common +
                            mapOf(
                                Placeholders.PR_MAX_FILES_BACKEND.name to prMaxFilesBackend.toString(),
                                Placeholders.PR_MAX_LINES_BACKEND.name to prMaxLinesBackend.toString(),
                                Placeholders.PR_MAX_FILES_FRONTEND.name to prMaxFilesFrontend.toString(),
                            ),
                        commitDocuments,
                    )
                DeliveryPhase.IMPLEMENT ->
                    buildImplementPrompt(templates, common, issueKey, branch, tddRequired, prTitleFormat, commitDocuments, runTests, closesIssues)
                DeliveryPhase.REVIEW ->
                    buildReviewPrompt(templates, common, issueKey, approvalThreshold, runTests) +
                        if (snapshot != null) "\n\n" + buildSourcesBlock(issueKey, summary, snapshot) else ""
                DeliveryPhase.PREPARATION, DeliveryPhase.TESTING, DeliveryPhase.TEST_RESULT ->
                    "Task $issueKey is in QA (${task.phase}) — the human QA team is verifying. Claude does not run in this phase."
                DeliveryPhase.DONE -> "Task $issueKey is already done."
            }

        // Expert-Mode skills (gstack /commands + superpowers:) exist only in the bot's Claude environment.
        val expertBlock = if (expertMode && engineId == "anthropic") buildExpertSkillsBlock(task.phase, runTests) else ""

        val guidanceBlock = buildGuidanceBlock(task, guidance)

        val handoffBlock = buildPriorWorkBlock(priorTargetWork)

        val continueBlock = if (continueMode) buildContinueBlock(issueKey, commitDocuments) else ""
        // The task's own phase snapshot decides the first phase: it is per issue type, not always RESEARCH.
        val firstPhase = task.phasesList().firstOrNull() == task.phase
        val jiraInputBlock =
            when {
                !firstPhase -> ""
                snapshot != null && jiraContext != null -> buildJiraAndSourcesInputBlock(issueKey)
                snapshot != null -> buildSourcesInputBlock(issueKey)
                jiraContext != null -> buildJiraInputBlock(issueKey)
                else -> ""
            }
        // Research reading the snapshot names the conflicts between its sources, in lines the portal reads back.
        val conflictsBlock = if (snapshot != null && task.phase == DeliveryPhase.RESEARCH) buildConflictsBlock(issueKey) else ""
        // Only when the ticket linked something: an instruction to open an empty list is noise.
        val descriptionLinksBlock =
            if (snapshot == null && jiraContext?.customSections.orEmpty().any { it.label == DESCRIPTION_LINKS_LABEL }) {
                buildDescriptionLinksBlock(issueKey, task.phase)
            } else {
                ""
            }
        val assembled =
            base + multiRepoBlock + handoffBlock + expertBlock + continueBlock + jiraInputBlock + conflictsBlock +
                descriptionLinksBlock + guidanceBlock
        // No Claude session runs in QA or DONE, and only phases that change code have tests to leave to CI.
        val writesCode = task.phase == DeliveryPhase.IMPLEMENT || task.phase == DeliveryPhase.REVIEW
        return if (task.phase.isQaPhase || task.phase == DeliveryPhase.DONE) {
            assembled
        } else {
            assembled + codeSessionPolicies(runTests = runTests || !writesCode, documentsOnBranch = commitDocuments, templates = templates)
        }
    }

    /** Appended when re-running an interrupted phase: the agent resumes from its on-disk work. */
    private fun buildContinueBlock(
        issueKey: String,
        commitDocuments: Boolean,
    ): String {
        // With the branch off the documents were never committed, so "look at your commits" would send the agent to an empty log.
        val whereItIs =
            if (!commitDocuments) {
                "Your partial work is in the working copy: the docs/$issueKey/ files (they are NOT committed\n" +
                    "            and must not be) and, for IMPLEMENT, commits and code changes."
            } else {
                // Twelve spaces match the block's indentation: `trimIndent()` runs after interpolation, so a shallower line would shift the rest.
                "Your partial work\n            is ALREADY on the branch: commits, the docs/$issueKey/ files, and (for IMPLEMENT) code changes."
            }
        return """


            ================================================================
            CONTINUE — this phase was interrupted before completion
            ================================================================
            A previous session for this phase did NOT finish (it was interrupted or stopped). $whereItIs
            Do NOT start over. First inspect what you already did:
              - `git log --oneline -20` and `git diff` on the current branch,
              - the docs/$issueKey/ files.
            Then CONTINUE from where it stopped and finish the phase's deliverable — redo only what's missing or
            broken. For IMPLEMENT specifically, if the change is already in place, your remaining job is to push
            and open the pull request — or, if this repo turned out to need no change, follow OUTCOME B in the
            DONE section (write implement.md explaining why and finish cleanly, with no PR).
            """.trimIndent()
    }

    private fun buildPriorWorkBlock(priorWork: String?): String {
        val trimmed = priorWork?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return """


            ================================================================
            PRIOR REPO WORK — already completed for earlier repos in this phase
            ================================================================
            The phase doc(s) below have just been produced by previous Claude sessions
            on the same task, in other repos. Treat them as authoritative context for
            decisions that affect cross-repo contracts. Do NOT contradict them silently —
            if you must diverge, call out the divergence explicitly in your own phase doc.

            $trimmed
            """.trimIndent()
    }

    private fun buildMultiRepoBlock(
        task: DeliveryTask,
        current: DeliveryRepoTarget,
        primaryRepo: String,
    ): String {
        val others = task.targetsSorted(primaryRepo).filter { it.repo != current.repo }
        if (others.isEmpty()) return ""
        val othersListing = others.joinToString("\n") { "- ${it.repo} (branch: ${it.branch}${it.prUrl?.let { p -> ", PR: $p" } ?: ""})" }
        return """


            ================================================================
            CROSS-REPO CONTEXT — ${task.issueKey} touches multiple repositories
            ================================================================
            You are working in repo `${current.repo}` (branch `${current.branch}`).
            This task also has changes happening in:
            $othersListing

            CONTRACT COMPATIBILITY (MANDATORY):
            - The split of work across repos is intentional. Treat the OTHER repos
              as black boxes you must stay compatible with.
            - If your changes alter an API surface (HTTP route, function signature,
              event schema, DB column read by another service, etc.) that another
              repo in this task depends on, the contract MUST stay backwards-compatible
              within this PR. If it can't be backwards-compatible, document it
              explicitly in your phase doc under "# Cross-repo contract changes".
            - When unsure, read the other repo's branch on disk (sibling directory
              under the same parent) — but do NOT modify files outside `${current.repo}`.
            """.trimIndent()
    }

    private fun buildExpertSkillsBlock(
        phase: DeliveryPhase,
        runTests: Boolean,
    ): String {
        val skills = EXPERT_SKILLS[phase]?.filter { (name, _) -> runTests || name !in TEST_DRIVEN_SKILLS } ?: return ""
        val skillsList = skills.joinToString("\n") { (name, desc) -> "- `$name` — $desc" }
        return """


            ================================================================
            EXPERT MODE — available expert skills for this phase
            ================================================================
            You have the following expert skills that match this phase, from two
            sources: gstack slash-commands (installed at ~/.claude/skills/gstack/) and
            the superpowers plugin (skills prefixed `superpowers:`). USE them when the
            task profile fits — don't force them. Invoke a gstack command by its name
            (e.g. "/investigate"); invoke a superpowers skill by its name (e.g.
            "superpowers:systematic-debugging") or by the natural trigger phrases in
            its description.

            $skillsList

            GUIDANCE:
            - Prefer skills over ad-hoc reasoning when the skill clearly applies.
            - Do NOT invoke /ship, /land-and-deploy, or /document-release — the
              Delivery Portal owns the release and docs pipeline separately.
            - Keep your final deliverable (docs/<ISSUE>/<phase>.md or the code diff)
              as the primary artifact — skill outputs are tools, not the end product.
            - Briefly note in the final document WHICH skills you used and what they
              contributed, so reviewers can retrace your work.

            INSIGHTS — for every skill you actually invoked AND that produced something
            useful (a found bug, security finding, unexpected risk, design fix, etc.),
            emit a single block in this exact format AT THE END of your output:

                === SKILL INSIGHT ===
                source: <skill-name>
                summary: <one-paragraph plain-text takeaway, 3–6 sentences max,
                no headings, no bullets — just what a teammate needs to know>
                === END INSIGHT ===

            Rules for insights:
            - One block per skill. Skip the skill entirely if it didn't add value.
            - Keep summary self-contained — don't reference "the output above".
            - No code blocks, no markdown headings inside the summary.
            - Don't fabricate insights for skills you didn't run.
            """.trimIndent()
    }

    /** Curated per-phase skill list for Expert Mode. */
    private val EXPERT_SKILLS: Map<DeliveryPhase, List<Pair<String, String>>> =
        mapOf(
            DeliveryPhase.RESEARCH to
                listOf(
                    "/investigate" to
                        "Systematic debugging with root-cause analysis. Four phases: investigate, analyze, hypothesize, implement. Iron Law: no fixes without root cause. Ideal for bug-flavored AIS tickets.",
                    "/office-hours" to
                        "YC-style forcing questions (Builder mode) to expose demand reality, status quo, desperate specificity, narrowest wedge. Use for unclear/under-specified requirements.",
                    "/learn" to "Search prior project learnings — 'didn't we fix this before?' Check before deep-diving into a new area.",
                    "superpowers:systematic-debugging" to
                        "Root-cause-first debugging loop (superpowers plugin). On bug-flavored tickets, establish the true cause before any fix.",
                    "superpowers:brainstorming" to
                        "Structured ideation (superpowers plugin). Map the solution space before settling on a research direction.",
                ),
            DeliveryPhase.DESIGN to
                listOf(
                    "/design-consultation" to
                        "Design system research: aesthetic, typography, color, layout, spacing, motion. Use when the ticket has UI scope.",
                    "/plan-design-review" to "Designer's-eye plan review with 0–10 ratings per dimension; proposes fixes to reach 10.",
                    "/design-shotgun" to "Generate multiple AI design variants with a comparison board. Good when UI direction is open.",
                    "/office-hours" to "Builder mode for weighing trade-offs and selecting between architectural options.",
                ),
            DeliveryPhase.PLAN to
                listOf(
                    "/plan-eng-review" to
                        "Eng-manager-mode review: architecture, data flow, edge cases, test coverage, performance. Locks in the execution plan.",
                    "/plan-ceo-review" to
                        "CEO/founder-mode rethink: challenge premises, find the 10-star product, adjust scope. Four modes: expansion / selective / hold / reduction.",
                    "/plan-devex-review" to "Developer experience plan review for any internal APIs or tooling the feature introduces.",
                    "/autoplan" to
                        "One command runs CEO + design + eng + DX reviews sequentially and produces a reviewed plan. High cost, high value on larger tickets.",
                    "/plan-tune" to "Tune AskUserQuestion sensitivity — use only if the plan generation is asking too much / too little.",
                    "superpowers:writing-plans" to
                        "Turn the goal into a concrete, reviewable execution plan (superpowers plugin): phases, steps and verification.",
                    "superpowers:brainstorming" to "Explore architectural trade-offs and alternatives (superpowers plugin) before locking the plan.",
                ),
            DeliveryPhase.IMPLEMENT to
                listOf(
                    "/investigate" to "Invoke when an unexpected failure appears during implementation — before fixing.",
                    "/careful" to
                        "Enable before touching destructive ops (rm -rf, DROP TABLE, force-push, kubectl delete). Warns and requires confirmation.",
                    "/qa" to "Test-fix-verify loop after the main implementation lands. Catches regressions atomically.",
                    "/design-html" to "For UI-heavy tickets: generate production-quality HTML/CSS with proper reflow and dynamic layout.",
                    "/freeze" to
                        "Restrict edits to a single directory for the session — useful when debugging to prevent accidental 'fixes' elsewhere.",
                    "superpowers:test-driven-development" to
                        "Red-green-refactor discipline (superpowers plugin): write the failing test first, then minimal code to pass.",
                    "superpowers:executing-plans" to
                        "Drive an approved plan to completion step-by-step (superpowers plugin), keeping scope and verification in check.",
                    "superpowers:using-git-worktrees" to
                        "Isolate parallel or risky work in a dedicated git worktree (superpowers plugin) to keep the main checkout clean.",
                ),
            DeliveryPhase.REVIEW to
                listOf(
                    "/review" to "Pre-landing diff review: SQL safety, LLM trust boundaries, conditional side effects, structural issues.",
                    "/cso" to
                        "Chief Security Officer audit: secrets archaeology, dependency supply chain, OWASP Top 10, STRIDE. Use for security-sensitive changes.",
                    "/codex" to "Independent second opinion via OpenAI Codex CLI. Three modes: review / challenge / consult.",
                    "/devex-review" to "Live DX audit — navigates docs, times TTHW, screenshots error messages. For API/tooling changes.",
                    "/design-review" to
                        "Designer's-eye QA: visual inconsistency, spacing, hierarchy, AI slop. Fixes issues with before/after screenshots.",
                    "superpowers:requesting-code-review" to
                        "Package a focused, reviewable change request (superpowers plugin) with the right context for reviewers.",
                    "superpowers:receiving-code-review" to "Systematically triage and act on review feedback (superpowers plugin) before landing.",
                    "superpowers:verification-before-completion" to
                        "Prove the change actually works (superpowers plugin) — verify behavior before marking the phase done.",
                ),
        )

    /**
     * The curated per-phase expert skills as DTOs, shared with the frontend via `GET /api/delivery/expert-skills`. A `superpowers:`-prefixed
     * name is a superpowers-plugin skill, anything else a gstack slash-command. No QA/DONE.
     */
    fun expertSkills(): Map<DeliveryPhase, List<ExpertSkillDto>> =
        EXPERT_SKILLS.mapValues { (_, skills) ->
            skills.map { (name, desc) -> ExpertSkillDto(name = name, source = sourceOf(name), desc = desc) }
        }

    private fun sourceOf(name: String): String = if (name.startsWith("superpowers:")) "superpowers" else "gstack"

    /**
     * Assembled line by line, not as an indented template: flush-left multi-line text interpolated into a `trimIndent()` template makes
     * the common indent zero and leaves the block ragged.
     */
    private fun buildContextBlock(
        issueKey: String,
        summary: String,
        ctx: JiraContext,
    ): String =
        buildString {
            appendLine("JIRA ISSUE: $issueKey")
            appendLine("Summary: $summary")
            appendLine("Type: ${ctx.issueType ?: "Unknown"}")
            appendLine("Priority: ${ctx.priority ?: "Unknown"}")
            if (!ctx.affectedProducts.isNullOrBlank()) appendLine("Affected Products: ${ctx.affectedProducts}")
            if (!ctx.description.isNullOrBlank()) {
                appendLine()
                appendLine("DESCRIPTION:")
                appendLine(ctx.description)
            }
            if (!ctx.acceptanceCriteria.isNullOrBlank()) {
                appendLine()
                appendLine("ACCEPTANCE CRITERIA:")
                appendLine(ctx.acceptanceCriteria)
            }
            append(jiraCustomSectionsBlock(ctx.customSections))
            append(jiraCommentsBlock(ctx.comments, newSince = null, descriptor = TICKET_DISCUSSION_DESCRIPTOR))
            append(jiraAttachmentsBlock(ctx.attachmentPaths))
            append(jiraSourceBlock(ctx.sourceNotes))
        }.trimEnd()

    /**
     * What a phase reading the snapshot is told when it gets no excerpt: where the snapshot is, what each part holds, the reading order,
     * and that it is everything (the agent reaches no Jira, Figma, Confluence or data API). A snapshot Jira changed since says so.
     */
    internal fun buildSourcesBlock(
        issueKey: String,
        summary: String,
        snapshot: PhaseSnapshot,
    ): String =
        buildString {
            appendLine("JIRA ISSUE: $issueKey")
            appendLine("Summary: $summary")
            appendLine()
            appendLine("TASK SOURCES — everything the portal collected about $issueKey, in snapshot ${snapshot.number}${collectedOf(snapshot)}:")
            sourcesListing(snapshot).forEach(::appendLine)
            appendLine(
                "Read ${SnapshotCollection.TICKET} first, then the index, and open whatever the work needs. You have no access to " +
                    "${linkedServices(snapshot)} yourself: this folder is everything the portal could give you. Read it; " +
                    "never write into it.",
            )
            staleLineOf(snapshot)?.let(::appendLine)
            appendLine(
                "If something you need is not in the snapshot, say plainly that the portal did not provide it — never that " +
                    "the ticket lacks it.",
            )
        }.trimEnd()

    /**
     * What a phase reading the snapshot WITH the Jira excerpt is told after it: the snapshot adds the whole ticket as collected and
     * everything it links to, and the excerpt, read at this phase's start, is the newer of the two.
     */
    internal fun buildSourcesAddendum(
        issueKey: String,
        snapshot: PhaseSnapshot,
    ): String =
        buildString {
            val dir = snapshot.dir.toString().trimEnd('/')
            appendLine(
                "TASK SOURCES — beyond the excerpt above, everything the portal collected about $issueKey, in snapshot " +
                    "${snapshot.number}${collectedOf(snapshot)}:",
            )
            appendLine(
                "- $dir/${SnapshotCollection.TICKET} — the whole Jira issue as it was then: every field, every comment, the " +
                    "parent, the web links, and its attachments listed. The excerpt above was read at this phase's start: where " +
                    "the two differ, the excerpt is the newer",
            )
            appendLine(
                "- $dir/${SnapshotCollection.INDEX} — every source the snapshot holds — ${linkedSources(snapshot)} the ticket " +
                    "links to — and what it wanted and could not load, with why",
            )
            appendLine("- $dir/${SnapshotCollection.ATTACHMENTS}/ — the issue's own files")
            appendLine(
                "\"Everything\" in the excerpt above means that live read alone: this snapshot was given to you too — use and " +
                    "describe what it holds.",
            )
            appendLine(
                "Open whatever the work needs. What the ticket links to on ${linkedServices(snapshot)} is here, not on the " +
                    "web — you have no access to those yourself, whatever DESCRIPTION LINKS says — and the index says what was " +
                    "loaded. Any other link, such as a public web page, is not in the snapshot: fetch it (WebFetch) when the work " +
                    "needs it. Read the snapshot; never write into it.",
            )
            snapshot.staleSince?.let {
                appendLine(
                    "Jira changed after this snapshot was collected (noticed ${SNAPSHOT_TIME.format(it)}): the excerpt above is " +
                        "current, but the snapshot's ticket.md and what it links to may be older — say so wherever it could matter.",
                )
            }
            appendLine(
                "If something you need is in neither the excerpt nor the snapshot, say plainly that the portal did not provide " +
                    "it — never that the ticket lacks it.",
            )
        }.trimEnd()

    /** [buildJiraInputBlock] for a phase reading the snapshot with the excerpt. */
    private fun buildJiraAndSourcesInputBlock(issueKey: String) =
        """


        ================================================================
        RECORD THE JIRA INPUT YOU WERE GIVEN
        ================================================================
        This is the first phase of $issueKey, so the document you produce in this
        phase MUST open with a section:

        ## Jira Input
        - Repeat, verbatim, the lines from "WHAT THE PORTAL READ FROM JIRA" above.
        - Name the snapshot you read (TASK SOURCES above), and list what its
          sources/index.md says it holds and what it could not load.
        - Then state whether that was enough to do this phase properly, and name
          exactly what was missing if it was not (for example: no description, no
          mock-ups, acceptance criteria absent).

        Be blunt here. A phase that ran on a one-line summary is a phase whose
        output cannot be trusted, and the person reading your document is the one
        who can fix that — but only if you tell them.
        """.trimIndent()

    /**
     * Research reading the snapshot names the conflicts between its sources instead of choosing: a section at the top of research.md in
     * lines the portal reads back ([com.synder.cruise.delivery.docs.ResearchConflicts]). Every `Conflict:` line goes to the Jira issue
     * for the assignee to settle and holds the autopilot.
     */
    private fun buildConflictsBlock(issueKey: String) =
        """


        ================================================================
        NAME THE CONFLICTS BETWEEN THE SOURCES
        ================================================================
        The description, the mock-ups, the linked pages and issues, the technical
        details and the newest comments routinely disagree. Picking one quietly is
        how a task reaches QA built to the wrong requirement.

        Put a section at the top of docs/$issueKey/research.md (right after the
        Jira Input section, when one is asked for), headed:

        ## Open questions and conflicts

        One line per finding, in exactly this form:
        - Conflict: <A> (<source>) vs <B> (<source>) — <what it changes> — proceeding with: <reading>
        - Open question: <what is left open> — <what it changes> — proceeding with: <assumption>
        Or, when you found neither, the single line: None found.

        A conflict is two sources asking for different things, or an ask that meets
        the data: the system already does it, or the fact it rests on is false. That
        the system does not yet do what the ticket asks is the task, not a conflict.
        A newer comment that deliberately changes the description settles it — that
        is not a conflict; a mock-up, page or data that still disagrees with the
        settled requirement is. Never write a Conflict line to say there is none:
        every Conflict line is posted to Jira.
        Then proceed: state the assumption and keep working — never stop and wait.
        The portal posts every Conflict line to the Jira issue for the assignee to
        settle, and holds the task for a person.
        """.trimIndent()

    /**
     * The snapshot for a session other than a phase's own (review fixes, QA rework, bug fix, QA hand-over): where it is and what it holds.
     */
    fun buildSourcesPointer(
        taskKey: String,
        snapshot: PhaseSnapshot,
    ): String =
        buildString {
            appendLine(
                "TASK SOURCES — everything the portal collected about $taskKey, the task this work belongs to, in snapshot " +
                    "${snapshot.number}${collectedOf(snapshot)}; open it when the work needs the ticket in full:",
            )
            sourcesListing(snapshot).forEach(::appendLine)
            appendLine("Read it; never write into it.")
            staleLineOf(snapshot)?.let(::appendLine)
        }.trimEnd()

    /** What the snapshot folder holds, by absolute path. */
    private fun sourcesListing(snapshot: PhaseSnapshot): List<String> {
        val dir = snapshot.dir.toString().trimEnd('/')
        return listOf(
            "- $dir/${SnapshotCollection.TICKET} — the whole Jira issue: every field, every comment (oldest first — the newest " +
                "one wins), the parent, the web links, and its attachments listed",
            "- $dir/${SnapshotCollection.INDEX} — every source the snapshot holds — ${linkedSources(snapshot)} the ticket " +
                "links to — and what it wanted and could not load, with why",
            "- $dir/${SnapshotCollection.ATTACHMENTS}/ — the issue's own files",
        )
    }

    /**
     * What the snapshot's index may hold of what the ticket links to: Jira issues, then the sources of each connector the organization
     * may use ([PhaseSnapshot.connectors]); the data API is named after its product.
     */
    private fun linkedSources(snapshot: PhaseSnapshot): String =
        listed(
            listOf("the Jira issues") + Integration.SNAPSHOT_CONNECTORS.filter { it in snapshot.connectors }.mapNotNull { sourcesOf(it, snapshot) },
            "and",
        )

    /** The services the portal reads the ticket's links on for the agent, e.g. "Jira, Figma, Confluence or Acme". */
    private fun linkedServices(snapshot: PhaseSnapshot): String =
        listed(listOf("Jira") + Integration.SNAPSHOT_CONNECTORS.filter { it in snapshot.connectors }.mapNotNull { serviceOf(it, snapshot) }, "or")

    /** [items] as a sentence: "a", "a and b", "a, b and c", with [last] between the last two. */
    private fun listed(
        items: List<String>,
        last: String,
    ): String = if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + " $last " + items.last()

    /**
     * How the prompts name the sources of [connector]; the data API is named after [PhaseSnapshot.dataApiName], or "API data" if none.
     */
    private fun sourcesOf(
        connector: Integration,
        snapshot: PhaseSnapshot,
    ): String? =
        when (connector) {
            Integration.FIGMA -> "Figma designs"
            Integration.CONFLUENCE -> "Confluence pages"
            Integration.DATA_API -> snapshot.dataApiName?.let { "$it data" } ?: "API data"
            Integration.CLOUDWATCH -> "log lines"
            else -> null
        }

    /** The service a link to a source of [connector] points at; the data API's is its product, or "the data API". */
    private fun serviceOf(
        connector: Integration,
        snapshot: PhaseSnapshot,
    ): String? =
        when (connector) {
            Integration.FIGMA -> "Figma"
            Integration.CONFLUENCE -> "Confluence"
            Integration.DATA_API -> snapshot.dataApiName ?: "the data API"
            else -> null
        }

    private fun collectedOf(snapshot: PhaseSnapshot): String = snapshot.collectedAt?.let { " (collected ${SNAPSHOT_TIME.format(it)})" } ?: ""

    private fun staleLineOf(snapshot: PhaseSnapshot): String? =
        snapshot.staleSince?.let {
            "Jira changed after this snapshot was collected (noticed ${SNAPSHOT_TIME.format(it)}): a newer edit or comment may " +
                "be missing from it — say so wherever it could matter."
        }

    /** [buildJiraInputBlock] for a phase reading the snapshot: the document opens with what the snapshot gave it. */
    private fun buildSourcesInputBlock(issueKey: String) =
        """


        ================================================================
        RECORD THE SOURCES YOU WERE GIVEN
        ================================================================
        This is the first phase of $issueKey, so the document you produce in this
        phase MUST open with a section:

        ## Jira Input
        - Name the snapshot you read, and list what its sources/index.md says it
          holds and what it could not load.
        - Then state whether that was enough to do this phase properly, and name
          exactly what was missing if it was not (for example: no description, no
          mock-ups, acceptance criteria absent).

        Be blunt here. A phase that ran on a one-line summary is a phase whose
        output cannot be trusted, and the person reading your document is the one
        who can fix that — but only if you tell them.
        """.trimIndent()

    /**
     * The manager-mapped extra fields, each under its own heading and rendered like DESCRIPTION. Shared with the chat prompt builder so
     * the two renderings do not drift.
     */
    internal fun jiraCustomSectionsBlock(sections: List<JiraContextSection>): String =
        buildString {
            for (section in sections) {
                appendLine()
                appendLine("${section.label.uppercase()}:")
                appendLine(section.text)
            }
        }

    /** The ticket's own images, already on disk: the agent opens files, it cannot fetch from Jira. */
    internal fun jiraAttachmentsBlock(paths: List<String>): String =
        if (paths.isEmpty()) {
            ""
        } else {
            "\nJIRA ATTACHMENTS (the ticket's own images, already downloaded — open and inspect these files):\n" +
                paths.joinToString("\n") { "- $it" } + "\n"
        }

    /**
     * States what the portal read out of Jira and that this is all there is, so an empty ticket is not mistaken for a failed read.
     */
    internal fun jiraSourceBlock(notes: List<String>): String =
        if (notes.isEmpty()) {
            ""
        } else {
            "\nWHAT THE PORTAL READ FROM JIRA — you have no direct access to Jira, so this is everything:\n" +
                notes.joinToString("\n") { "- $it" } +
                "\nDo not describe the ticket's Jira content beyond what is listed here. If something you need " +
                "is missing, say plainly that the portal did not provide it — never that the ticket lacks it.\n"
        }

    /**
     * Appended on the task's FIRST phase only: its document opens with what it was given, so a run from a one-line summary is visible.
     */
    private fun buildJiraInputBlock(issueKey: String) =
        """


        ================================================================
        RECORD THE JIRA INPUT YOU WERE GIVEN
        ================================================================
        This is the first phase of $issueKey, so the document you produce in this
        phase MUST open with a section:

        ## Jira Input
        - Repeat, verbatim, the lines from "WHAT THE PORTAL READ FROM JIRA" above.
        - Then state whether that was enough to do this phase properly, and name
          exactly what was missing if it was not (for example: no description, no
          mock-ups, acceptance criteria absent).

        Be blunt here. A phase that ran on a one-line summary is a phase whose
        output cannot be trusted, and the person reading your document is the one
        who can fix that — but only if you tell them.
        """.trimIndent()

    /**
     * The human instruction for this run, headed by what it is. A change request is a verdict on existing output; a brief is the input for
     * output that does not exist. Calling a brief "your previous output needs revision" invites the agent to invent a baseline.
     */
    internal fun buildGuidanceBlock(
        task: DeliveryTask,
        guidance: PhaseGuidance?,
    ): String {
        val text = guidance?.text?.trim()
        if (guidance == null || text.isNullOrEmpty()) return ""
        // The guidance is joined AFTER trimIndent(), never interpolated: it is multi-line at column 0 and would zero the common indent.
        val head =
            when (guidance.kind) {
                PhaseGuidance.Kind.CHANGES ->
                    """
                    ================================================================
                    USER FEEDBACK — rework requested
                    ================================================================
                    Your previous output for the ${task.phase.name} phase was reviewed and needs revision.
                    Use your previous output as a baseline and address the following feedback precisely:
                    """.trimIndent()
                PhaseGuidance.Kind.BRIEF ->
                    """
                    ================================================================
                    CHAT BRIEF — the input for this phase
                    ================================================================
                    This brief came out of a chat session held before the phase started, and it is the
                    decision the team has already taken. It takes precedence over your own reading of the
                    ticket: where the two differ, follow the brief, and say so in your document rather than
                    quietly choosing one. If work for this phase already exists on the branch, reconcile it
                    with the brief.
                    """.trimIndent()
            }
        val tail =
            when (guidance.kind) {
                PhaseGuidance.Kind.CHANGES -> "\n\nKeep everything that already works; change only what's needed to satisfy the feedback."
                PhaseGuidance.Kind.BRIEF -> ""
            }
        return "\n\n" + head + "\n\n" + text + tail
    }

    /**
     * An analysis phase's prompt (Research, Design, Plan) from the project's template: [values] plus the three load-bearing parts, the
     * document with its sections, the rule against AI trailers, and what to do with the document once written.
     */
    private fun buildAnalysisPrompt(
        phase: DeliveryPhase,
        templates: PromptTemplates,
        values: Map<String, String>,
        commitDocuments: Boolean,
    ): String {
        val key = requireNotNull(PromptKey.of(phase))
        val issueKey = values.getValue(Placeholders.ISSUE_KEY.name)
        return PromptTemplateRenderer.render(
            key,
            templates.body(key),
            values +
                mapOf(
                    Placeholders.COMMIT_RULE.name to NO_AI_TRAILERS_RULE,
                    Placeholders.DOCUMENT.name to
                        "Create a file docs/$issueKey/${PHASE_DOC.getValue(phase)} with these sections:\n" + PhaseDocuments.sectionHeadings(phase),
                    Placeholders.DOCUMENT_FILING.name to documentFilingLine(!commitDocuments, commitInstruction(phase, issueKey)),
                ),
        )
    }

    /** The commit rule of every phase but Implement ([buildImplementPrompt] has its own words). */
    private const val NO_AI_TRAILERS_RULE = "- NO AI attribution, sign-off, or trailer lines in commits"

    /**
     * What to do with the document once written. Spelling both outcomes avoids a failed `git add` mid-phase when the exclude rule is
     * missed. A [Placeholders.DOCUMENT_FILING] value: its later lines follow the template's indentation.
     */
    private fun documentFilingLine(
        documentsInStore: Boolean,
        commitInstruction: String,
    ): String =
        if (documentsInStore) {
            "Do NOT commit it and do NOT `git add` it — the portal files the document itself, and this\n" +
                "directory is ignored in this working copy. Leave the file where you wrote it."
        } else {
            commitInstruction
        }

    /** How an analysis phase ends while its documents live on the branch: a local commit of the file it just wrote. */
    private fun commitInstruction(
        phase: DeliveryPhase,
        issueKey: String,
    ): String =
        when (phase) {
            DeliveryPhase.RESEARCH ->
                "After creating the file, commit it locally to the branch with message: \"$issueKey: Research phase complete\".\n" +
                    "DO NOT push to remote — the first push happens in the IMPLEMENT phase."
            DeliveryPhase.DESIGN ->
                "After creating the file, commit locally with message: \"$issueKey: Design phase complete\".\n" +
                    "DO NOT push to remote — the first push happens in the IMPLEMENT phase."
            DeliveryPhase.PLAN ->
                "After creating the file:\n" +
                    "1. Commit with message: \"$issueKey: Plan phase complete\"\n" +
                    "   (commit ONLY locally — DO NOT push. The first remote push happens in the IMPLEMENT phase.)"
            // The phases that write no analysis document have none.
            else -> ""
        }

    /** The document each phase that writes one produces; the rest write code. */
    private val PHASE_DOC =
        mapOf(
            DeliveryPhase.RESEARCH to "research.md",
            DeliveryPhase.DESIGN to "design.md",
            DeliveryPhase.PLAN to "plan.md",
        )

    /**
     * Appended when the ticket handed over links and this phase writes a document. Listing links does not make reading them part of the
     * job, so the fetch is a numbered step and every link's outcome is a section of the deliverable, where a skipped link becomes visible.
     */
    private fun buildDescriptionLinksBlock(
        issueKey: String,
        phase: DeliveryPhase,
    ): String {
        // IMPLEMENT writes code, not a document, and the earlier phases already read and wrote up the links.
        val doc = PHASE_DOC[phase] ?: return ""
        return """


            ================================================================
            OPEN THE LINKS THE TICKET GAVE YOU
            ================================================================
            DESCRIPTION LINKS above is what the ticket body points at. The portal opened
            none of them — that is your job, and it comes before writing.

            1. Fetch every link listed there (WebFetch).
            2. Record what came back in docs/$issueKey/$doc, in a section:

               ## Linked Sources
               - <url> — what it says, and what it changes for this phase
               - <url> — COULD NOT READ (login page / 403 / timeout — say which)

            Every listed link gets its own line. A link nobody opened is a requirement
            nobody read, and with no line here that is invisible to everyone after you.
            """.trimIndent()
    }

    /** "Read docs/<key>/<phase>.md first." listing only the prior phases included in this task. */
    private fun priorDocsLine(
        task: DeliveryTask,
        issueKey: String,
    ): String {
        val seq = task.phasesList()
        val priorIncluded = seq.takeWhile { it != task.phase }.mapNotNull { PHASE_DOC[it] }
        if (priorIncluded.isEmpty()) return ""
        return "Read " + priorIncluded.joinToString(", ") { "docs/$issueKey/$it" } + " first."
    }

    /**
     * IMPLEMENT's steps and retry loop: the red-green loop with tests on; with tests left to CI the same order without test steps.
     */
    private fun implementSteps(
        branch: String,
        runTests: Boolean,
        commitStep: String,
    ): String =
        if (runTests) {
            """
            STEPS:
            1. Ensure you are on branch: $branch
            2. Generate tests from Acceptance Criteria (annotate with AC reference)
            3. Run tests → they MUST FAIL (RED phase)
            4. Implement the solution following the plan
            5. Run tests → fix until all pass (GREEN phase)
            6. Run linter → fix any issues
            7. Perform a diff review — ensure no unintended changes
            8. $commitStep

            RETRY LOOP:
            If tests fail OR linting fails → fix → re-run → repeat until GREEN
            """.trimIndent()
        } else {
            """
            STEPS:
            1. Ensure you are on branch: $branch
            2. Implement the solution following the plan
            3. Build what you changed → fix until it compiles
            4. Run linter → fix any issues
            5. Perform a diff review — ensure no unintended changes
            6. $commitStep
            Do NOT write or run tests in this session — CI runs them on the pull request.

            RETRY LOOP:
            If the build OR linting fails → fix → re-run → repeat until both are clean
            """.trimIndent()
        }

    private fun buildImplementPrompt(
        templates: PromptTemplates,
        values: Map<String, String>,
        issueKey: String,
        branch: String,
        tddRequired: Boolean,
        prTitleFormat: String,
        commitDocuments: Boolean,
        runTests: Boolean,
        closesIssues: List<String> = emptyList(),
    ): String {
        // Substituted after the template's indentation is settled ([Placeholders.TDD_RULE] is LATE): an interpolated line with its own
        // indent would skew it. With tests left to CI no test is written, so "write them first" has nothing to apply to.
        val tddRule =
            if (tddRequired && runTests) {
                "\n- Use Test-Driven Development (TDD): write tests FIRST, then implement"
            } else {
                ""
            }
        val verificationResults =
            if (runTests) {
                "test results, linter output"
            } else {
                "build and linter output — tests are not run in this session; CI runs them"
            }
        val prTitleRule = buildPrTitleRule(prTitleFormat, issueKey)
        // implement.md is a phase document in either outcome; the Files setting says whether it belongs on the branch. Every line about
        // committing says the document is no part of it, or an agent forces the ignored file in with `git add -f`.
        val noChangeDocFiling =
            if (!commitDocuments) {
                "- leave it where you wrote it (the portal files it; do NOT `git add` or commit it),"
            } else {
                "- commit it locally,"
            }
        val commitStep =
            if (commitDocuments) {
                "Commit all changes"
            } else {
                "Commit your code changes — nothing under docs/$issueKey/ (see OUTPUT)"
            }
        val documentFiling =
            if (commitDocuments) {
                "Commit it to the branch with your work, before the push."
            } else {
                // One line: it is interpolated into a template trimmed afterwards, where a shallower line would shift the rest.
                "Do NOT commit it and do NOT `git add` it — not with `-f` either: the portal files the document itself, and " +
                    "docs/$issueKey/ is ignored in this working copy on purpose. Leave the file where you wrote it."
            }
        val committed =
            if (commitDocuments) {
                "- all changes are committed,"
            } else {
                "- your code changes are committed — docs/$issueKey/implement.md is not: the portal files it,"
            }
        // The portal requests reviewers itself on entering REVIEW; say so, or the agent attaches reviewers nobody accepted.
        val noReviewersRule =
            """

            Do NOT request reviewers on the pull request, and do NOT pass --reviewer to `gh pr create`.
            The portal assigns them when the Review phase starts.
            """.trimIndent()
        val staticBody =
            PromptTemplateRenderer.render(
                PromptKey.IMPLEMENT,
                templates.body(PromptKey.IMPLEMENT),
                values +
                    mapOf(
                        Placeholders.TDD_RULE.name to tddRule,
                        Placeholders.COMMIT_RULE.name to "- NO attribution or sign-off trailer lines in commits",
                        Placeholders.STEPS.name to implementSteps(branch, runTests, commitStep),
                        Placeholders.IMPLEMENT_DOCUMENT.name to
                            """
                            1. Create docs/$issueKey/implement.md with:
                               # Executive Summary
                               # Verification Results ($verificationResults)
                               # Implementation Log
                               # Migration/Config changes
                               (DB migrations, schema changes, config/env/feature-flag changes this repo's work introduces,
                               and anything that must be run or set before/when deploying. Write exactly "None" if there are none.)
                               # Post-Implementation Notes
                               (For an OUTCOME B no-change repo, the Executive Summary explains why no change is needed; the other sections may be brief.)
                               $documentFiling
                            """.trimIndent(),
                        Placeholders.PULL_REQUEST.name to
                            """
                            Steps 2-4 apply to OUTCOME A only (skip them for an OUTCOME B no-change repo):
                            2. Push the branch to origin: git push -u origin $branch
                            3. Open a Pull Request with `gh pr create` (title per the PR TITLE FORMAT below, body = implementation summary).
                            4. Print the full PR URL (https://github.com/<org>/<repo>/pull/<number>) on its own line.
                            """.trimIndent() + closingLines(closesIssues),
                    ),
            )
        // The PR-title rule, no-reviewers rule and two outcomes follow the template: they are the portal's, not a project's to rewrite.
        val doneBlock =
            """

            DONE means ONE of these two outcomes is fully true — do NOT end your turn until one is:

            OUTCOME A — you made changes (the normal case):
            $committed
            - the branch is pushed to origin (git push -u origin $branch),
            - a Pull Request is OPEN,
            - the full PR URL is printed on its own line.
            An OPEN pull request is your deliverable here — a local commit is NOT enough.

            OUTCOME B — this repo needs NO change:
            Only if, after reading the plan and inspecting this repo, you are confident $issueKey requires
            no code change in THIS repo (the work belongs to other repos in this task). Then:
            - create docs/$issueKey/implement.md whose "# Executive Summary" states that no change is
              needed in this repo and WHY,
            $noChangeDocFiling
            - print this exact line on its own line: NO CHANGE NEEDED IN THIS REPO
            Do NOT open an empty or trivial PR just to satisfy a checklist.

            Do NOT stop after editing files or committing without completing one of the two outcomes above,
            and do NOT just summarise the changes.
            """.trimIndent()
        return listOf(staticBody, prTitleRule, noReviewersRule, doneBlock).joinToString("\n")
    }

    /** Context for a rework attempt: what the previous (merged) fix did and what QA said after. */
    data class ReworkContext(
        val attempt: Int,
        val previousPrUrls: List<String>,
        val previousFixReport: String?,
        val humanComments: List<String>,
    )

    private const val MAX_FIX_REPORT_CHARS = 4_000

    /** "REWORK ATTEMPT #N" preamble: previous PR(s), previous fix report, operator feedback. */
    internal fun reworkBlock(rework: ReworkContext?): String {
        if (rework == null) return ""
        val prs = rework.previousPrUrls.ifEmpty { listOf("(previous PR url unknown)") }.joinToString(", ")
        val report =
            rework.previousFixReport
                ?.take(MAX_FIX_REPORT_CHARS)
                ?.let { "\nPREVIOUS FIX REPORT (what the last attempt did — do NOT just repeat it):\n$it\n" }
                ?: ""
        val human =
            if (rework.humanComments.isEmpty()) {
                ""
            } else {
                "\nOPERATOR FEEDBACK:\n" + rework.humanComments.joinToString("\n") { "- ${it.take(MAX_COMMENT_CHARS)}" } + "\n"
            }
        val preamble =
            """
            REWORK ATTEMPT #${rework.attempt}: a previous fix for this bug was already MERGED ($prs), but QA
            re-tested and sent the bug back — it is NOT actually fixed (or it regressed). Read the Jira
            comments (especially [NEW since last fix]) and the screenshots to understand what still fails,
            figure out why the previous fix was insufficient, and implement a better fix on the NEW branch.
            """.trimIndent()
        return "\n" + preamble + "\n" + report + human
    }

    /**
     * The lines that make GitHub close the task's issues on merge: one `Closes org/repo#123` per issue. Empty for a task without one.
     */
    private fun closingLines(issues: List<String>): String =
        if (issues.isEmpty()) {
            ""
        } else {
            "\n   The PR body ends with these lines, each on its own, so GitHub closes the task's issues when it merges:\n" +
                issues.joinToString("\n") { "   Closes $it" }
        }

    /**
     * Prompt for the automated QA bug-fix flow. The session picks the repo(s) the bug touches, cuts [fixBranch] off the task's CURRENT
     * branch ([taskBranch]), fixes, pushes and opens one PR per touched repo with base = [taskBranch]. It MUST print every PR URL so the
     * backend can attach reviewers and monitor the PRs.
     */

    fun buildBugFixPrompt(
        bugKey: String,
        bugSummary: String,
        bugDescription: String?,
        taskBranch: String,
        repos: List<String>,
        fixBranch: String,
        reviewersByRepo: Map<String, List<String>> = emptyMap(),
        reviewersFrontend: String,
        jiraComments: List<JiraComment> = emptyList(),
        newCommentsSince: Instant? = null,
        screenshotPaths: List<String> = emptyList(),
        rework: ReworkContext? = null,
        // "Run tests in agent sessions": off, the build and linter verify the fix and CI runs the tests.
        runTests: Boolean = true,
        // Whether docs/{bugKey}/fix-report.md is committed with the fix: only when the branch is a storage target, else the portal files it.
        // No default: it is the project's Files setting.
        commitFixReport: Boolean,
        /** The project's templates, for its rules; the code's own by default. */
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
    ): String {
        val steps =
            bugDescription?.trim()?.takeIf { it.isNotEmpty() }
                ?: "(no description provided — investigate from the bug summary)"
        val repoList =
            repos.joinToString("\n") { "   - $it (sibling directory; the task branch \"$taskBranch\" is checked out there)" }
        // The backend provisioned per-repo worktrees detached at the task branch tip: the agent must NOT checkout/pull.
        val branchSteps =
            "1. cd into the repo. You are ALREADY on the correct base (the task branch's tip, detached) — " +
                "do NOT checkout $taskBranch and do NOT pull.\n" +
                "            2. Cut the fix branch: `git checkout -B $fixBranch`."
        val reviewersBlock = buildReviewersBlock(reviewersByRepo, reviewersFrontend)
        val commentsBlock = jiraCommentsBlock(jiraComments, newCommentsSince)
        val reproduceStep =
            if (runTests) {
                "3. Reproduce the bug, write a failing test that captures it, then fix until the test passes."
            } else {
                "3. Reproduce the bug by reading the code path it describes, then fix it. Do NOT write or run tests — " +
                    "CI runs them on the pull request."
            }
        val verificationSection = if (runTests) "Tests added" else "Verification"
        // One line either way: it is interpolated into the template below, and trimIndent runs after that.
        val reportStaysPut =
            " Do NOT commit the fix report and do NOT `git add` it — the portal files it itself, and docs/$bugKey/ is ignored " +
                "in this working copy; leave the file where you wrote it."
        val lintAndCommit =
            when {
                runTests && commitFixReport ->
                    "Then run the linter, fix any issues, and commit everything together " +
                        "(code, the failing-then-passing test, and the fix report)."
                runTests -> "Then run the linter, fix any issues, and commit the code and the failing-then-passing test together.$reportStaysPut"
                commitFixReport ->
                    "Then build what you changed and run the linter, fix what they report, and commit everything together " +
                        "(the code and the fix report)."
                else -> "Then build what you changed and run the linter, fix what they report, and commit the code.$reportStaysPut"
            }
        // The template is split into staticTop + commentsBlock + staticBody and joined AFTER trimIndent(): a column-0 multi-line block inside
        // a trimIndent() template zeroes the common indent. Join variable blocks post-trim (as buildImplementPrompt does).
        val staticTop =
            """
            You are a Cruise Developer fixing a QA bug on a delivery task.

            BUG: $bugKey — "$bugSummary"
            STEPS TO REPRODUCE / DETAILS:
            $steps
            """.trimIndent()
        val staticBody =
            """
            CONTEXT:
            - The delivery task is on branch: $taskBranch (the same branch name exists in each repo below).
            - Repos available to you — decide which repo(s) this bug actually affects (it may be one or several):
            $repoList

            YOUR GOAL is to OPEN A PULL REQUEST with the fix. A local commit is NOT a deliverable on its
            own — you are only done once the fix branch is PUSHED to origin, a PR is OPEN, and you have
            printed the PR URL. Do NOT stop after editing files or committing, and do NOT just summarise
            the changes — pushing and opening the PR is the single most important part of this task.

            RULES:
            - Investigate the code to determine which repo(s) the bug lives in. Only touch repos that need the fix.
            - NO TODO or placeholder comments.
            - NO attribution or sign-off trailer lines in commits.

            STEPS (per affected repo):
            $branchSteps
            $reproduceStep
            4. Write the fix report to `docs/$bugKey/fix-report.md` with EXACTLY these sections:
               `# Fix report — $bugKey`, then `## Root cause`, `## Reproduction`, `## The fix`, `## $verificationSection`, `## Risk & impact`.
               $lintAndCommit
            5. Push the branch: `git push -u origin $fixBranch`.
            6. Open the PR: `gh pr create --base "$taskBranch" --head "$fixBranch" --title "$bugKey [AI fix]: $bugSummary" --body "<short summary of the fix>"`.
            7. Print the PR URL it returns, on its own line.

            DONE means ALL of these are true — do NOT end your turn until then:
            - the fix branch is pushed to origin,
            - a PR is open with base `$taskBranch`,
            - the full PR URL (https://github.com/<org>/<repo>/pull/<number>) is printed on its own line.
            If a repo genuinely needs no change, don't open a PR there — but you must still finish the repo(s) that do.
            """.trimIndent()
        return listOf(
            staticTop,
            commentsBlock,
            screenshotsBlock(screenshotPaths),
            reworkBlock(rework),
            staticBody,
            reviewersBlock,
        ).joinToString("\n") +
            codeSessionPolicies(runTests, documentsOnBranch = commitFixReport, templates = templates)
    }

    /**
     * Prompt to address review feedback on an open QA bug-fix PR; stays on the fix branch, no new PRs. The session reads the comments
     * itself (`gh`), so [bots] and [blockers] name which authors are review bots and whose CHANGES_REQUESTED still stands; without them every
     * comment would weigh the same. [stillUnanswered] are people's comments an earlier session left without a reply, listed by id.
     */
    fun buildBugFixReviewPrompt(
        repo: String,
        fixBranch: String,
        humanComment: String? = null,
        bots: Set<String> = emptySet(),
        blockers: List<String> = emptyList(),
        runTests: Boolean = true,
        stillUnanswered: List<GitHubReviewComment> = emptyList(),
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
        /** The project's Files setting: whether the branch is where the task's documents and fix reports are kept. */
        documentsOnBranch: Boolean,
    ): String {
        val verify =
            if (runTests) {
                "run tests + linter until green"
            } else {
                "build what you changed and run the linter until both are clean"
            }
        val portalAsk =
            if (humanComment.isNullOrBlank()) {
                ""
            } else {
                // Labelled BLOCKING on purpose: a person typed this into Request Changes about this very fix.
                "- A reviewer requested this change from the delivery portal. Treat it as BLOCKING and " +
                    "address it specifically, in addition to any GitHub comments — $humanComment"
            }
        val whoIsWho =
            listOf(
                "- Review bots (their comments are ADVISORY, never BLOCKING): " +
                    bots.sorted().joinToString(", ").ifEmpty { "none configured" },
                "- BLOCKING right now (CHANGES_REQUESTED still standing): " +
                    blockers.filterNot { it in bots }.joinToString(", ").ifEmpty { "nobody" },
                "- Every other author is a human leaving ADVISORY comments.",
            ).joinToString("\n            ")
        // Joined after trimIndent: a multi-line block interpolated into the template breaks its indentation.
        val owedBlock =
            if (stillUnanswered.isEmpty()) {
                ""
            } else {
                "\n\nSTILL UNANSWERED — comments people wrote that an earlier session was given and left without a reply. " +
                    "Answer each one in this session:\n" +
                    stillUnanswered.joinToString("\n") { c ->
                        val kind = if (c.path != null) "inline, thread=${PortalReplies.threadOf(c)}" else "review-summary"
                        "- [id=${c.id}, kind=$kind, author=${c.user}]: ${c.body.lineSequence().first().take(200)}"
                    }
            }
        return """
            You are a Cruise Developer addressing review feedback on a QA bug-fix PR.

            - Repo: $repo. You are on branch: $fixBranch — STAY on it. Do NOT create new branches or PRs.
            - Find the open PR for this branch and read every comment on it: the inline review comments
              (`gh api repos/{owner}/{repo}/pulls/<n>/comments`), the review summaries (`…/pulls/<n>/reviews`)
              and the PR conversation (`…/issues/<n>/comments`). A comment in the conversation is review
              feedback like any other.
            $portalAsk

            WHO WROTE WHAT (the portal's own record, not a guess — use it to weigh each comment):
            $whoIsWho

            - The work here is THIS bug fix: the scope rules below are the boundary of what you may change.
            - Address the comments that survive the judgement rules below: fix the code, $verify,
              then commit.
            - Push to the same branch ($fixBranch) and reply to every comment you judged — including the
              ones you are declining, and why. A HUMAN is always answered, even when you could not commit
              or push (rule 5 below). End every reply with ${PortalReplies.MARKER}: GitHub does not show it,
              and a comment that carries it is one of your own earlier replies — never answer it. A thread
              whose last comment is your reply needs no second one.
            - Reply to an inline comment on its thread, to the thread's FIRST comment: a reply's in_reply_to_id,
              else its own id. GitHub takes no reply to a reply, and a follow-up like "any feedback?" is one.
            - Reply to a review summary or a conversation comment — neither has a thread — with a PR comment
              that @-mentions its author: `gh pr comment <n> --body "@<user> <your reply>"`.
            """.trimIndent() + owedBlock + REVIEW_COMMENT_JUDGEMENT + codeSessionPolicies(runTests, documentsOnBranch, templates)
    }

    /** Prompt to fix FAILING CI on an open QA bug-fix PR; stays on the fix branch, no new PRs. */
    fun buildCiFixPrompt(
        repo: String,
        branch: String,
        ciDetails: String? = null,
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
        /** The project's Files setting: whether the branch is where the task's documents and fix reports are kept. */
        documentsOnBranch: Boolean,
    ): String {
        // Without a digest the agent goes to look through `gh`, the only route a session reaches; the CircleCI token never enters its environment.
        val investigate =
            if (ciDetails != null) {
                """
                - What CI reported is below — start from these exact failures instead of re-running whole
                  suites to rediscover them. Reproduce the listed failures locally, fix, then verify.

                $ciDetails
                """.trimIndent()
            } else {
                """
                - The open PR for this branch has failing CI checks. Investigate what failed:
                  run `gh pr checks` to see which checks are red, and `gh run view --log-failed` (GitHub Actions)
                  or open the CI provider's logs for the failing job.
                """.trimIndent()
            }
        return """
            You are a Cruise Developer fixing FAILING CI on an open pull request.

            - Repo: $repo. You are on branch: $branch — STAY on it. Do NOT create new branches or PRs.
            """.trimIndent() + "\n" + investigate + "\n" +
            """
            - Fix the root cause (failing tests, lint, type errors, build), run the relevant checks LOCALLY
              until they pass, then commit.
            - Push to the same branch ($branch). Do NOT open a new PR — the existing PR re-runs CI on push.
            """.trimIndent() + codeSessionPolicies(runTests = true, documentsOnBranch = documentsOnBranch, templates = templates)
    }

    /** One repository a Jira hand-over answers about: its change in [diffFile] and its code at [codeDir]. */
    data class JiraHandoverRepo(
        val repo: String,
        val prNumber: Int?,
        val baseBranch: String,
        /** The file, in the session's working directory, holding `git diff origin/{base}...HEAD`. */
        val diffFile: String,
        /** The diff stopped short of the whole change; the rest is in the code. */
        val diffTruncated: Boolean,
        /** Where the repository is checked out at the pull request's head, readable by the session. */
        val codeDir: String,
        /** implement.md and review.md as far as they exist: background, the diff is what counts. */
        val docs: Map<String, String>,
    )

    /**
     * The QA hand-over that approving REVIEW starts: a read-only session working out from the ticket and the final pull requests what goes
     * into the Jira fields [fields] names. It answers in lists; the portal composes the fields ([JiraHandoverComposer]), so the prompt asks
     * for content and the composer owns the shape and the item limits. With [qaFollows] false the task closes with QA skipped: the
     * hand-over is the release's, and [fields] holds Migration config alone.
     */
    fun buildJiraHandoverPrompt(
        issueKey: String,
        summary: String,
        jira: JiraContext?,
        repos: List<JiraHandoverRepo>,
        fields: HandoverFields,
        /** The snapshot of the task's sources the session may open besides; null means none. */
        snapshot: PhaseSnapshot? = null,
        /** The engine has a shell and reads by it, in repositories the sandbox shows read-only (Codex, Gemini); false means read tools only (Claude). */
        readsByShell: Boolean = false,
        /** A QA phase follows; false when the task closes after this, with QA skipped. */
        qaFollows: Boolean = true,
    ): String =
        buildString {
            val notes = HandoverField.QA_NOTES in fields
            val migration = HandoverField.MIGRATION_CONFIG in fields
            val written = HandoverField.entries.filter { it in fields }.joinToString(" and ") { it.label }
            val kind = if (qaFollows) "QA" else "release"
            appendLine(
                "You are writing the $kind hand-over for $issueKey: what goes into the Jira ${if (notes && migration) "fields" else "field"} $written,",
            )
            val readers =
                if (qaFollows) {
                    "read by a QA engineer and the person deploying the release before testing."
                } else {
                    "read by the person deploying the release. This change skips QA: it is released after this review."
                }
            if (readsByShell) {
                appendLine("$readers You may read and nothing else: you read")
                appendLine("and search by running commands — cat, rg, git log, git diff — in repositories mounted read-only, where a write")
                appendLine("fails. Do not try to change a file, commit or push, and do not write to GitHub or Jira.")
            } else {
                appendLine("$readers You can read files and nothing else:")
                appendLine("you cannot run commands, change a file, commit, push, or write to GitHub or Jira.")
            }
            appendLine()
            appendLine("THE TICKET")
            if (jira != null) {
                appendLine(buildContextBlock(issueKey, summary, jira))
            } else {
                appendLine("JIRA ISSUE: $issueKey")
                appendLine("Summary: $summary")
                appendLine("The portal could not read the issue from Jira — work from the summary and the pull requests.")
            }
            snapshot?.let {
                appendLine()
                appendLine(buildSourcesPointer(issueKey, it))
            }
            appendLine()
            appendLine("THE PULL REQUESTS — their final state, after review. Each change is in a file in your working directory;")
            appendLine("each repository, checked out at that change, is at the path given. Read the code around every change to see")
            appendLine("what else uses what changed: callers, shared code, other screens, integrations, reports, background jobs.")
            for (r in repos) {
                val pr = r.prNumber?.let { "pull request #$it, " }.orEmpty()
                val cut = if (r.diffTruncated) " (cut short — the rest of the change is in the code)" else ""
                appendLine("- ${r.repo}: ${pr}base ${r.baseBranch}. Change: ${r.diffFile}$cut. Code: ${r.codeDir}")
            }
            val docs = repos.flatMap { r -> r.docs.map { (name, text) -> "${r.repo}/$name" to text } }
            if (docs.isNotEmpty()) {
                appendLine()
                appendLine("WHAT THE DEVELOPER AND THE REVIEWERS WROTE — background only; the change itself is what counts:")
                for ((name, text) in docs) {
                    appendLine("=== $name ===")
                    appendLine(text.take(HANDOVER_DOC_CHARS).trimEnd())
                    if (text.length > HANDOVER_DOC_CHARS) appendLine("[… cut at $HANDOVER_DOC_CHARS characters]")
                }
            }
            appendLine()
            appendLine("YOUR LAST MESSAGE IS ONE JSON OBJECT, NOTHING BEFORE OR AFTER IT:")
            val keys =
                buildList {
                    if (notes) {
                        add("\"whatToTestOnTopOfTheTicket\": [\"...\"]")
                        add("\"whatElseCouldBeAffected\": [\"...\"]")
                    }
                    if (migration) add("\"migrationConfig\": [{\"repo\": \"...\", \"change\": \"...\"}]")
                }
            appendLine("{" + keys.joinToString(", ") + "}")
            if (notes) {
                appendLine()
                append(
                    """
                    whatToTestOnTopOfTheTicket — 0-${JiraHandoverComposer.MAX_TEST_ITEMS} items: behaviour of this change that the ticket does not already describe —
                    special cases the code handles, limits, defaults, things that now behave differently on purpose. Never repeat
                    the ticket.
                    whatElseCouldBeAffected — 0-${JiraHandoverComposer.MAX_AFFECTED_ITEMS} items: other features, screens, integrations, reports or background jobs
                    that use what changed and may now behave differently. Empty when the change touches nothing beyond the ticket.

                    For both lists:
                    - Facts only. Say WHAT behaves differently or may be affected — never HOW to test it: no steps, clicks,
                      tools, environments or test-data recipes.
                    - In the product's own words. No class, file, method, table or field names, no code, no paths, no links,
                      no pull request or commit numbers, no repository names.
                    - One item is one sentence, at most 200 characters.
                    - Nothing to say: an empty list. Never an item like "None", "N/A" or "Nothing".
                    """.trimIndent(),
                )
                appendLine()
            }
            if (migration) {
                appendLine()
                append(
                    """
                    migrationConfig — 0-${JiraHandoverComposer.MAX_MIGRATION_ITEMS} items, only what the release needs: database schema or data migrations, new or
                    changed settings, environment variables, feature flags, manual steps before or after deploying. One line per
                    change, with the repository it is in; table, column, setting and variable names are welcome here, paths and
                    links are not. No such change: an empty list — the field then says "None".
                    """.trimIndent(),
                )
                appendLine()
            }
        }

    /** How much of each implement.md and review.md a hand-over is shown. */
    private const val HANDOVER_DOC_CHARS = 8_000

    /**
     * The card's Merge conflicts session: [baseBranch] is merged into a task branch whose pull request conflicts, and the base wins every
     * conflict. The session must say what it dropped, since a merge commit does not show it.
     */
    fun buildMergeConflictsPrompt(
        issueKey: String,
        repo: String,
        branch: String,
        baseBranch: String,
        runTests: Boolean,
        templates: PromptTemplates = PromptTemplates.BUILT_IN,
        /** The project's Files setting: whether the branch is where the task's documents and fix reports are kept. */
        documentsOnBranch: Boolean,
    ): String =
        """
        You are a Cruise Developer resolving MERGE CONFLICTS between the branch of $issueKey and $baseBranch.

        - Repo: $repo. You are on branch: $branch — STAY on it. Do NOT create new branches or pull requests.
        - Bring the branch up to date first: `git fetch origin`, then `git pull --no-rebase origin $branch`.
        - Learn what this task changed before you merge: `git log --oneline origin/$baseBranch..HEAD` and
          `git diff origin/$baseBranch...HEAD`.
        - Then `git merge origin/$baseBranch`. A merge only: NEVER rebase, NEVER force-push.
          If the merge reports no conflicts, go straight to the build step.
        - Resolve every conflict with $baseBranch as the source of truth:
          - keep everything $baseBranch changed;
          - re-apply this task's change on top wherever it fits without undoing what $baseBranch changed;
          - where the two cannot be combined, keep $baseBranch's version and note what of the task you dropped.
        - Change nothing outside the conflicts except what the build needs after the merge. No refactoring, no
          "improvements".
        - Build and lint what you touched, and fix only what the merge broke.
        - Conclude the merge with `git commit --no-edit` — git's own merge message, and no editor: there is no terminal
          to type into. NO attribution, sign-off or trailer lines. Then push it: git push origin $branch.
          If the push is rejected because the branch moved, `git pull --no-rebase origin $branch`, build again and push
          again — never force. The existing pull request updates on push — do NOT open another one, and
          do NOT request reviewers.
        - End with a summary for the reviewer: every file you resolved, and for each change of the task you dropped,
          what it was and why it could not stay.
        """.trimIndent() + codeSessionPolicies(runTests, documentsOnBranch, templates)

    /** "QA SCREENSHOTS" section: absolute paths of downloaded images the agent should open. */
    internal fun screenshotsBlock(paths: List<String>): String =
        if (paths.isEmpty()) {
            ""
        } else {
            "\nQA SCREENSHOTS (open and inspect these image files — they show the actual failure):\n" +
                paths.joinToString("\n") { "- $it" } + "\n"
        }

    private const val MAX_COMMENT_CHARS = 2_000
    private const val MAX_COMMENTS_SECTION_CHARS = 15_000

    /** What the comments are in the bug-fix flow: QA talking about a failure it just saw. */
    private const val QA_REPORTS_DESCRIPTOR = "QA's reports and clarifications"

    /**
     * The heading the ticket's own links are rendered under. Shared with [JiraPhaseContextReader]: the instruction to open them is keyed
     * off this label, so drift would silently drop it.
     */
    internal const val DESCRIPTION_LINKS_LABEL = "Description links"

    private val SNAPSHOT_TIME: DateTimeFormatter =
        DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm 'UTC'")
            .withZone(ZoneOffset.UTC)

    /** What they are on a task's own issue: the discussion the description was never updated with. */
    internal const val TICKET_DISCUSSION_DESCRIPTOR =
        "the ticket's discussion; requirements and decisions here are BINDING even when the description " +
            "above still says otherwise — the newest comment wins"

    /**
     * "RECENT JIRA COMMENTS" section: oldest-first rendering with per-comment and per-section caps and [NEW since last fix] marks.
     * The budget is selected newest-first, so the most recent comments are kept, then rendered chronologically.
     */
    internal fun jiraCommentsBlock(
        comments: List<JiraComment>,
        newSince: Instant?,
        descriptor: String = QA_REPORTS_DESCRIPTOR,
    ): String {
        if (comments.isEmpty()) return ""
        val fmt =
            DateTimeFormatter
                .ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneOffset.UTC)
        // Select from newest backward so the budget cut drops the oldest, not the newest.
        var budget = MAX_COMMENTS_SECTION_CHARS
        val kept = mutableListOf<JiraComment>()
        for (c in comments.asReversed()) {
            val stamp = c.created?.let { fmt.format(it) } ?: "unknown time"
            val newMark = if (newSince != null && c.created?.isAfter(newSince) == true) " [NEW since last fix]" else ""
            val line = "- [$stamp] ${c.author ?: "unknown"}$newMark: ${c.text.take(MAX_COMMENT_CHARS)}"
            if (line.length > budget) break
            budget -= line.length
            kept.add(0, c) // prepend to restore chronological order
        }
        if (kept.isEmpty()) return ""
        val body =
            buildString {
                for (c in kept) {
                    val stamp = c.created?.let { fmt.format(it) } ?: "unknown time"
                    val newMark = if (newSince != null && c.created?.isAfter(newSince) == true) " [NEW since last fix]" else ""
                    appendLine("- [$stamp] ${c.author ?: "unknown"}$newMark: ${c.text.take(MAX_COMMENT_CHARS)}")
                }
            }.trimEnd()
        return "\nRECENT JIRA COMMENTS (oldest first, times UTC — $descriptor):\n$body\n"
    }

    /** Renders the configured PR title template, literally substituting {issueKey} and {description}. */
    private fun renderPrTitle(
        format: String,
        issueKey: String,
        description: String = "<short description>",
    ): String =
        format
            .replace("{issueKey}", issueKey)
            .replace("{description}", description)

    /**
     * Builds the MANDATORY PR-title instruction (OUTPUT step) for [format]. The substitution note names only placeholders the format
     * contains; the Example line always shows a fully rendered title.
     */
    private fun buildPrTitleRule(
        format: String,
        issueKey: String,
    ): String {
        val hasIssueKey = format.contains("{issueKey}")
        val hasDescription = format.contains("{description}")
        val substitutionNote =
            when {
                hasIssueKey && hasDescription ->
                    ", with {issueKey} replaced by the Jira issue key and {description} replaced by a short description of the change"
                hasDescription ->
                    ", with {description} replaced by a short description of the change"
                hasIssueKey ->
                    ", with {issueKey} replaced by the Jira issue key"
                else -> ""
            }
        val example = renderPrTitle(format, issueKey, "implement pending-job archive flow")
        return (
            "   PR TITLE FORMAT (MANDATORY): the title MUST follow this template$substitutionNote: \"$format\".\n" +
                "   Example: \"$example\"."
        )
    }

    /**
     * The numbered "Add reviewers" step for the bug-fix prompt ([buildBugFixPrompt]); `buildImplementPrompt` forbids reviewers instead.
     * Per repository: [reviewersByRepo] carries only the repositories this fix touches. The frontend list stays a list, so either can be
     * absent and an unconfigured step stays clear and properly numbered.
     */
    private fun buildReviewersBlock(
        reviewersByRepo: Map<String, List<String>>,
        reviewersFrontend: String,
    ): String {
        val perRepo = reviewersByRepo.filterValues { it.isNotEmpty() }
        val frontend = reviewersFrontend.trim()
        if (perRepo.isEmpty() && frontend.isEmpty()) {
            return "4. Add reviewers: assign per your team's convention (no default reviewers configured)."
        }
        val lines = mutableListOf<String>()
        perRepo.forEach { (repo, logins) -> lines += "   - $repo PRs: ${logins.joinToString(", ")}" }
        if (frontend.isNotEmpty()) lines += "   - Frontend PRs: $frontend"
        if (perRepo.isNotEmpty() && frontend.isNotEmpty()) {
            // The rule the portal applies to a task's own pull request, said here because on a fix PR the agent adds the reviewers.
            lines += "   - Mixed PRs: both"
            lines += "   - A fix that only touches frontend code: the frontend reviewers ONLY — do not add the others."
        }
        return (listOf("4. Add reviewers:") + lines).joinToString("\n")
    }

    private fun buildReviewPrompt(
        templates: PromptTemplates,
        values: Map<String, String>,
        issueKey: String,
        approvalThreshold: Int,
        runTests: Boolean,
    ): String =
        PromptTemplateRenderer.render(
            PromptKey.REVIEW,
            templates.body(PromptKey.REVIEW),
            values +
                mapOf(
                    Placeholders.VERIFY.name to if (runTests) "run tests" else "run the build and the linter",
                    Placeholders.APPROVAL_THRESHOLD.name to approvalThreshold.toString(),
                    Placeholders.COMMIT_RULE.name to NO_AI_TRAILERS_RULE,
                    Placeholders.MERGE_CONDITION.name to
                        """
                        MERGE CONDITION:
                        If PR has $approvalThreshold+ approvals AND at least one of them is from a human → report
                        "Ready to merge" and stop. Approvals from bot reviewers count toward the number but cannot carry it
                        alone: a pull request approved only by bots is NOT ready, and reporting it as ready does not move it
                        — the portal applies the same rule and holds the phase.
                        """.trimIndent(),
                ),
        )
}
