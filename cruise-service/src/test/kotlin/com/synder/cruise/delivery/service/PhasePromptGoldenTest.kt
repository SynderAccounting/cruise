package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Every prompt a local session can be started with, over the combinations that change its text — each phase with tests on
 * and off, its document committed or filed by the portal, with and without the Jira excerpt and the snapshot, continued,
 * with a change request or a brief, with the phase's skills on, on a task of several repositories — and the side sessions that carry
 * the code-session policies. Compared byte for byte with [PromptGoldens].
 */
class PhasePromptGoldenTest {
    /** One prompt: what a phase start would hand [PhasePromptBuilder.buildPrompt]. */
    data class PhaseCase(
        val phase: DeliveryPhase,
        val phases: String = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
        val runTests: Boolean = true,
        val commitDocuments: Boolean = true,
        val jira: JiraContext? = null,
        val snapshot: PhaseSnapshot? = null,
        val continueMode: Boolean = false,
        val guidance: PhaseGuidance? = null,
        val skillsOn: Boolean = false,
        val engineId: EngineId = EngineId.CLAUDE,
        val multiRepo: Boolean = false,
        val priorWork: String? = null,
        val tddRequired: Boolean = true,
        val prTitleFormat: String = "{issueKey} [AI]: {description}",
        val approvalThreshold: Int = 2,
    )

    @TestFactory
    fun `phase prompts are the golden ones`(): List<DynamicTest> =
        phaseCases().map { (name, case) ->
            DynamicTest.dynamicTest(name) { PromptGoldens.assertGolden(name, render(case)) }
        }

    /** The code's own project rules name no repository and no stack: they send a session to the repository's own documents. */
    @Test
    fun `the built-in project rules name no repository of anybody's`() {
        assertThat(PromptTemplateCatalog.builtin(PromptKey.PROJECT_RULES)).doesNotContain("core", "accounting", "React")
    }

    @TestFactory
    fun `side-session prompts are the golden ones`(): List<DynamicTest> =
        sideSessionCases().map { (name, prompt) ->
            DynamicTest.dynamicTest(name) { PromptGoldens.assertGolden(name, prompt()) }
        }

    companion object {
        const val KEY = "ACME-668"
        const val SUMMARY = "Amazon report is missing refunds"
        const val BRANCH = "ACME-668-AI-amazon-refunds"

        /** The templates the goldens are rendered with: the code's own, what a project reads until somebody writes another. */
        val SEED: PromptTemplates = PromptTemplates.BUILT_IN

        /**
         * The project's skills per phase every case is rendered with: listed only where the case runs its phase with skills on
         * a Claude session — required and offered ones, one needing tests, one not installed, one with a description on
         * several lines.
         */
        val SKILLS: List<MappedSkill> =
            listOf(
                skill(
                    DeliveryPhase.RESEARCH,
                    "investigate",
                    SkillMode.REQUIRE,
                    description = "Root-cause investigation:\n  reproduce, isolate, prove.",
                ),
                skill(DeliveryPhase.RESEARCH, "brainstorming", SkillMode.OFFER),
                skill(DeliveryPhase.DESIGN, "design-consultation", SkillMode.OFFER),
                skill(DeliveryPhase.PLAN, "writing-plans", SkillMode.REQUIRE),
                skill(DeliveryPhase.PLAN, "plan-eng-review", SkillMode.OFFER),
                skill(DeliveryPhase.IMPLEMENT, "test-driven-development", SkillMode.REQUIRE, needsTests = true),
                skill(DeliveryPhase.IMPLEMENT, "careful", SkillMode.OFFER),
                skill(DeliveryPhase.IMPLEMENT, "qa", SkillMode.OFFER, needsTests = true),
                skill(DeliveryPhase.REVIEW, "review", SkillMode.OFFER),
                skill(DeliveryPhase.REVIEW, "cso", SkillMode.OFFER),
                skill(DeliveryPhase.REVIEW, "broken", SkillMode.REQUIRE, status = SkillStatus.FAILED),
            )

        /** A skill the project gives [phase], as its mapping reads it. */
        fun skill(
            phase: DeliveryPhase,
            name: String,
            mode: SkillMode,
            needsTests: Boolean = false,
            status: SkillStatus = SkillStatus.READY,
            description: String = "What $name does.",
        ) = MappedSkill(
            phase = phase,
            mode = mode,
            skillId = UUID.nameUUIDFromBytes(name.toByteArray()),
            name = name,
            description = description,
            collectionId = UUID.nameUUIDFromBytes("gstack".toByteArray()),
            collection = "gstack",
            path = name,
            status = status,
            needsTests = needsTests,
            hasScripts = false,
        )

        fun render(
            case: PhaseCase,
            templates: PromptTemplates = SEED,
        ): String {
            val task =
                DeliveryTask(issueKey = KEY, phase = case.phase, summary = SUMMARY).apply {
                    phases = case.phases
                }
            val taskId = UUID.fromString("00000000-0000-0000-0000-000000000668")
            val core = DeliveryRepoTarget(taskId = taskId, repo = "core", branch = BRANCH)
            val accounting =
                DeliveryRepoTarget(taskId = taskId, repo = "accounting", branch = BRANCH).apply {
                    prUrl = "https://github.com/acme-org/accounting/pull/77"
                }
            task.repoTargets.add(core)
            if (case.multiRepo) task.repoTargets.add(accounting)
            val target = if (case.multiRepo) accounting else core
            return PhasePromptBuilder.buildPrompt(
                task = task,
                target = target,
                jiraContext = case.jira,
                guidance = case.guidance,
                skillsOn = case.skillsOn,
                phaseSkills = SKILLS.filter { it.phase == case.phase },
                priorTargetWork = case.priorWork,
                approvalThreshold = case.approvalThreshold,
                primaryRepo = "core",
                prMaxFilesBackend = 20,
                prMaxLinesBackend = 1000,
                prMaxFilesFrontend = 50,
                tddRequired = case.tddRequired,
                prTitleFormat = case.prTitleFormat,
                engineId = case.engineId,
                continueMode = case.continueMode,
                commitDocuments = case.commitDocuments,
                runTests = case.runTests,
                snapshot = case.snapshot,
                templates = templates,
            )
        }

        val JIRA =
            JiraContext(
                description = "The Amazon settlement report must include refunded orders.\n\nRefunds appear as negative lines.",
                acceptanceCriteria = "- Refunds are listed\n- Totals net them out",
                issueType = "Task",
                affectedProducts = "Acme Sync",
                priority = "High",
                customSections =
                    listOf(
                        JiraContextSection("Technical details", "Use the settlement v2 endpoint.\nKeep the old one for EU."),
                        JiraContextSection(PhasePromptBuilder.DESCRIPTION_LINKS_LABEL, "- https://example.com/spec\n- https://figma.com/file/abc"),
                    ),
                attachmentPaths = listOf("/opt/repos/.jira-scratch/ACME-668/0-mock.png", "/opt/repos/.jira-scratch/ACME-668/1-report.png"),
                comments =
                    listOf(
                        JiraComment(author = "kate", created = Instant.parse("2026-10-17T12:00:00Z"), text = "Refunds must show as negative lines."),
                        JiraComment(author = "oleg", created = Instant.parse("2026-10-18T08:30:00Z"), text = "Also partial refunds, please."),
                    ),
                sourceNotes = listOf("Description: 92 characters, complete.", "Attachments: 2 images downloaded."),
            )

        /** A ticket that could be read and says almost nothing: no description, no comments, no files. */
        val JIRA_MINIMAL =
            JiraContext(description = null, acceptanceCriteria = null, issueType = null, affectedProducts = null, priority = null)

        /** The excerpt without the ticket's links: no instruction to open them. */
        val JIRA_NO_LINKS = JIRA.copy(customSections = JIRA.customSections.filter { it.label != PhasePromptBuilder.DESCRIPTION_LINKS_LABEL })

        fun snapshot(stale: Boolean = false) =
            PhaseSnapshot(
                number = 3,
                status = SnapshotStatus.READY,
                dir = Path.of("/opt/repos/.sources/ACME-668/snap-3"),
                collectedAt = Instant.parse("2026-10-18T09:00:00Z"),
                staleSince = if (stale) Instant.parse("2026-10-19T10:15:00Z") else null,
                connectors = Integration.SNAPSHOT_CONNECTORS,
                dataApiName = "Acme",
            )

        val CHANGES = PhaseGuidance("The totals are wrong.\n\nAlso the export is missing partial refunds.", PhaseGuidance.Kind.CHANGES)
        val BRIEF = PhaseGuidance("Goal: list refunds.\n\nSteps:\n- read settlement v2\n- net the totals", PhaseGuidance.Kind.BRIEF)
        const val PRIOR_WORK =
            "## core — research.md\n\nThe report is built in SettlementReportService.\n  Indented line kept as is.\n"

        private val CODE_PHASES =
            listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)

        fun phaseCases(): List<Pair<String, PhaseCase>> =
            buildList {
                for (phase in CODE_PHASES) {
                    val p = phase.name.lowercase()
                    val base = PhaseCase(phase)
                    add("phase/$p/base" to base)
                    add("phase/$p/tests-off" to base.copy(runTests = false))
                    add("phase/$p/docs-in-store" to base.copy(commitDocuments = false))
                    add("phase/$p/jira" to base.copy(jira = JIRA))
                    add("phase/$p/jira-no-links" to base.copy(jira = JIRA_NO_LINKS))
                    add("phase/$p/jira-minimal" to base.copy(jira = JIRA_MINIMAL))
                    add("phase/$p/snapshot" to base.copy(snapshot = snapshot()))
                    add("phase/$p/jira-snapshot" to base.copy(jira = JIRA, snapshot = snapshot()))
                    add("phase/$p/jira-snapshot-stale" to base.copy(jira = JIRA, snapshot = snapshot(stale = true)))
                    add("phase/$p/continue" to base.copy(continueMode = true))
                    add("phase/$p/continue-docs-in-store" to base.copy(continueMode = true, commitDocuments = false))
                    add("phase/$p/changes" to base.copy(guidance = CHANGES))
                    add("phase/$p/brief" to base.copy(guidance = BRIEF))
                    add("phase/$p/skills" to base.copy(skillsOn = true))
                    add("phase/$p/skills-tests-off" to base.copy(skillsOn = true, runTests = false))
                    add("phase/$p/skills-other-engine" to base.copy(skillsOn = true, engineId = EngineId.CODEX))
                    add("phase/$p/multi-repo" to base.copy(multiRepo = true, priorWork = PRIOR_WORK))
                    add(
                        "phase/$p/all-on" to
                            base.copy(
                                runTests = false,
                                commitDocuments = false,
                                jira = JIRA,
                                snapshot = snapshot(stale = true),
                                continueMode = true,
                                guidance = CHANGES,
                                skillsOn = true,
                                multiRepo = true,
                                priorWork = PRIOR_WORK,
                            ),
                    )
                    add(
                        "phase/$p/all-on-brief" to
                            base.copy(jira = JIRA, guidance = BRIEF, skillsOn = true, multiRepo = true, priorWork = PRIOR_WORK),
                    )
                }
                // The first phase records its input, whichever phase that is.
                add("phase/plan/first-jira" to PhaseCase(DeliveryPhase.PLAN, phases = "PLAN,IMPLEMENT,REVIEW", jira = JIRA))
                add("phase/plan/first-snapshot" to PhaseCase(DeliveryPhase.PLAN, phases = "PLAN,IMPLEMENT,REVIEW", snapshot = snapshot()))
                add(
                    "phase/implement/first-jira-snapshot" to
                        PhaseCase(DeliveryPhase.IMPLEMENT, phases = "IMPLEMENT,REVIEW", jira = JIRA, snapshot = snapshot()),
                )
                add("phase/design/after-research-only" to PhaseCase(DeliveryPhase.DESIGN, phases = "RESEARCH,DESIGN,IMPLEMENT,REVIEW"))
                // IMPLEMENT's own settings.
                add("phase/implement/no-tdd" to PhaseCase(DeliveryPhase.IMPLEMENT, tddRequired = false))
                add("phase/implement/title-description-only" to PhaseCase(DeliveryPhase.IMPLEMENT, prTitleFormat = "{description}"))
                add("phase/implement/title-key-only" to PhaseCase(DeliveryPhase.IMPLEMENT, prTitleFormat = "{issueKey} [AI]"))
                add("phase/implement/title-literal" to PhaseCase(DeliveryPhase.IMPLEMENT, prTitleFormat = "AI change"))
                // REVIEW's threshold.
                add("phase/review/threshold-1" to PhaseCase(DeliveryPhase.REVIEW, approvalThreshold = 1))
                // No session runs in QA or DONE, and their text carries no policies.
                add("phase/preparation/base" to PhaseCase(DeliveryPhase.PREPARATION, phases = "RESEARCH,IMPLEMENT,REVIEW,PREPARATION"))
                add("phase/done/base" to PhaseCase(DeliveryPhase.DONE))
            }

        private val BUG_COMMENTS =
            listOf(
                JiraComment(author = "qa-anna", created = Instant.parse("2026-10-20T09:00:00Z"), text = "Refund line shows a positive amount."),
                JiraComment(author = "qa-anna", created = Instant.parse("2026-10-21T11:00:00Z"), text = "Still positive after the fix."),
            )

        private val UNANSWERED =
            listOf(
                GitHubReviewComment(
                    id = 501,
                    user = "kate",
                    body = "Why is this nullable?\nSecond line.",
                    path = "src/A.kt",
                    createdAt = "2026-10-20T10:00:00Z",
                ),
                GitHubReviewComment(id = 502, user = "oleg", body = "Any feedback?", path = null, createdAt = "2026-10-20T11:00:00Z"),
            )

        fun sideSessionCases(): List<Pair<String, () -> String>> =
            buildList {
                for (runTests in listOf(true, false)) {
                    for (commitFixReport in listOf(true, false)) {
                        val suffix = (if (runTests) "tests-on" else "tests-off") + if (commitFixReport) "-report-committed" else "-report-in-store"
                        add(
                            "side/bugfix/$suffix" to {
                                PhasePromptBuilder.buildBugFixPrompt(
                                    bugKey = "ACME-700",
                                    bugSummary = "Refund line positive",
                                    bugDescription = "1. Open the report\n2. See the refund line",
                                    taskBranch = BRANCH,
                                    repos = listOf("core", "accounting"),
                                    fixBranch = "ACME-700-fix",
                                    reviewersFrontend = "",
                                    runTests = runTests,
                                    commitFixReport = commitFixReport,
                                    templates = SEED,
                                )
                            },
                        )
                    }
                }
                add(
                    "side/bugfix/rework-prepared-reviewers" to {
                        PhasePromptBuilder.buildBugFixPrompt(
                            bugKey = "ACME-700",
                            bugSummary = "Refund line positive",
                            bugDescription = null,
                            taskBranch = BRANCH,
                            repos = listOf("core"),
                            fixBranch = "ACME-700-fix-r2",
                            reviewersByRepo = mapOf("core" to listOf("kate", "oleg")),
                            reviewersFrontend = "fe-lead",
                            jiraComments = BUG_COMMENTS,
                            newCommentsSince = Instant.parse("2026-10-21T00:00:00Z"),
                            screenshotPaths = listOf("/opt/repos/.jira-scratch/ACME-700/0.png"),
                            rework =
                                PhasePromptBuilder.ReworkContext(
                                    attempt = 2,
                                    previousPrUrls = listOf("https://github.com/acme-org/core/pull/12"),
                                    previousFixReport = "# Fix report — ACME-700\n## Root cause\nSign flipped.",
                                    humanComments = listOf("Check partial refunds too"),
                                ),
                            templates = SEED,
                            commitFixReport = true,
                        )
                    },
                )
                for (runTests in listOf(true, false)) {
                    add(
                        "side/bugfix-review/${if (runTests) "tests-on" else "tests-off"}" to {
                            PhasePromptBuilder.buildBugFixReviewPrompt(
                                repo = "core",
                                fixBranch = "ACME-700-fix",
                                runTests = runTests,
                                templates = SEED,
                                documentsOnBranch = true,
                            )
                        },
                    )
                }
                add(
                    "side/bugfix-review/asked-bots-blockers-owed" to {
                        PhasePromptBuilder.buildBugFixReviewPrompt(
                            repo = "core",
                            fixBranch = "ACME-700-fix",
                            humanComment = "Please cover partial refunds.",
                            bots = setOf("review-bot-one", "coderabbit"),
                            blockers = listOf("kate", "review-bot-one"),
                            runTests = false,
                            stillUnanswered = UNANSWERED,
                            templates = SEED,
                            documentsOnBranch = true,
                        )
                    },
                )
                add("side/ci-fix/no-details" to { PhasePromptBuilder.buildCiFixPrompt("core", BRANCH, templates = SEED, documentsOnBranch = true) })
                add(
                    "side/ci-fix/details" to {
                        PhasePromptBuilder.buildCiFixPrompt(
                            "core",
                            BRANCH,
                            "FAILED: SettlementReportSpec > refunds\n  expected -5 but was 5",
                            SEED,
                            documentsOnBranch = true,
                        )
                    },
                )
                for (runTests in listOf(true, false)) {
                    add(
                        "side/merge-conflicts/${if (runTests) "tests-on" else "tests-off"}" to {
                            PhasePromptBuilder.buildMergeConflictsPrompt(KEY, "core", BRANCH, "production", runTests, SEED, documentsOnBranch = true)
                        },
                    )
                }
                add(
                    "side/policies/code-session" to
                        { PhasePromptBuilder.codeSessionPolicies(runTests = true, templates = SEED, documentsOnBranch = true) },
                )
                add(
                    "side/policies/code-session-tests-off" to
                        { PhasePromptBuilder.codeSessionPolicies(runTests = false, templates = SEED, documentsOnBranch = true) },
                )
                // The project's documents kept by the portal — the setting a new project starts with.
                add(
                    "side/policies/code-session-docs-in-portal" to
                        { PhasePromptBuilder.codeSessionPolicies(runTests = true, templates = SEED, documentsOnBranch = false) },
                )
                add(
                    "side/ci-fix/docs-in-portal" to
                        { PhasePromptBuilder.buildCiFixPrompt("core", BRANCH, templates = SEED, documentsOnBranch = false) },
                )
                // Every other organization's: the neutral project rules in place of the seed project's.
                add("side/policies/code-session-built-in" to { PhasePromptBuilder.codeSessionPolicies(runTests = true, documentsOnBranch = true) })
            }
    }
}
