package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.domain.reposCsvToNames
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What the end of a QA rework owns on its task, written onto the task as it is once the reviewers have been asked again
 * and Jira moved and told: the Jira move and why it failed, a token problem the re-request ran into, and the comment
 * watermark. The status, and the QA agent's verdict the rework made obsolete, are written alongside — the status only
 * where the session left the task.
 */
private val QA_REWORK_END =
    OwnedFields(
        taskFields =
            listOf(
                DeliveryTask::jiraStatus,
                DeliveryTask::jiraTransitionError,
                DeliveryTask::githubTokenError,
                DeliveryTask::githubTokenErrorAt,
                DeliveryTask::qaCommentWatermark,
            ),
        targetFields = emptyList(),
    )

/**
 * Operator-triggered rework of the OPEN main PR on a QA-phase task — the "Changes by review" button.
 * A Claude session applies the feedback to the task's existing branch(es)/PR(s); on completion the
 * changed PR(s) get review re-requested, the task moves to the "reviewReady" status, and a summary
 * comment is posted.
 *
 * This used to run automatically too, polled from the jira-sync job on "in Rework with a new comment".
 * [ReworkTriageService] answers that signal now, and answers it differently: it takes the task back to
 * IMPLEMENT with what it found. Two loops on one signal would have fought each other, so only the
 * button is left here — a person asking for this explicitly, rather than a loop deciding.
 */
@Service
class QaCommentReworkService(
    private val taskRepository: DeliveryTaskRepository,
    private val jiraClient: JiraClient,
    private val gitHubClient: GitHubClient,
    private val agentSessionManager: AgentSessionManager,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val workspaceManager: SessionWorkspaceManager,
    private val gitExecutor: GitExecutor,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val phaseExecutor: PhaseExecutor,
    private val taskWriter: DeliveryTaskWriter,
    private val sources: SourceSettings,
    /** Where the project keeps the task's documents: the rework's prompt says whether they belong on the branch. */
    private val storageTargets: DocumentStorageTargets,
    /** Whether the task's phases read the snapshot of its sources; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** The project's prompt templates, for its rules in the rework's prompt; null only in tests that build this by hand. */
    private val promptTemplates: PromptTemplateSource? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    private val org: String
        get() = GitHubOrgName.require(deliverySettingsResolver)

    private val primaryRepo: String
        get() = PrimaryRepo.orderOf(deliverySettingsResolver)

    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    private val baseBranch: String
        get() = BaseBranch.require(deliverySettingsResolver)

    /** A target prepared for the rework session: its working dir, PR number, and pre-session HEAD. */
    data class PreparedTarget(
        val repo: String,
        val branch: String,
        val workingDir: String,
        val prNumber: Int?,
        val preHead: String?,
    )

    /** Chronological main-issue comments minus the bot's own; null on Jira read failure; none for a task made in Cruise. */
    private fun fetchHumanComments(task: DeliveryTask): List<JiraComment>? =
        if (!task.inJira) {
            emptyList()
        } else {
            readHumanComments(task)
        }

    private fun readHumanComments(task: DeliveryTask): List<JiraComment>? =
        try {
            jiraClient.getComments(task.issueKey, max = sources.jira().comments.qaRework).filter { !isBotComment(it) }
        } catch (e: Exception) {
            logger.warn { "qa-comment-rework: failed to read comments for ${task.issueKey}: ${e.message}" }
            null
        }

    /** A repository a QA rework works in: one whose pull request is not merged — a merged one's branch is done with. */
    private fun reworkable(target: DeliveryRepoTarget): Boolean = target.prUrl != null && target.prState != PrState.MERGED.name

    /** Shared launch core: prepare worktrees, build the prompt, start the session. Returns whether it started. */
    private fun launchRework(
        task: DeliveryTask,
        comments: List<JiraComment>,
    ): Boolean = taskGitHubIdentityService.onBehalfOfOwner(task) { launchReworkAsOwner(task, comments) }

    private fun launchReworkAsOwner(
        task: DeliveryTask,
        comments: List<JiraComment>,
    ): Boolean {
        val taskId = task.id!!
        // Both the operator path and the auto scan come through here, so the scope the operator last chose
        // keeps holding — including when the watchdog aborts a hung session and the scan re-triggers it.
        val targets = task.scopedTargets(primaryRepo).filter(::reworkable)
        if (targets.isEmpty()) {
            logger.warn { "qa-comment-rework: ${task.issueKey} has no PR-bearing targets — skipping" }
            return false
        }
        val prepared =
            targets.map { t ->
                val workingDir = workspaceManager.prepare(t.repo, t.branch, WorkspaceSpec.Branch(t.branch, baseBranch))
                PreparedTarget(
                    repo = t.repo,
                    branch = t.branch,
                    workingDir = workingDir,
                    prNumber = PrUrls.numberOf(t.prUrl),
                    preHead = gitHead(File("$reposBasePath/$workingDir")),
                )
            }
        val lastCommentAt = comments.mapNotNull { it.created }.maxOrNull()
        // The snapshot of the task's sources, when its phases read it: QA's comment may need the ticket in full.
        val snapshot = snapshotReadingService?.toRead(task)
        val templates = templatesOf(task)
        val prompt = buildQaCommentReworkPrompt(task, prepared, comments, snapshot, templates)
        return phaseExecutor.startForTask(
            ExecutionSpec(
                kind = ExecutionKind.QA_REWORK,
                taskId = taskId,
                issueKey = task.issueKey,
                phaseKey = task.phase.name,
                prompt = prompt,
                workingDir = prepared.first().workingDir,
                repo = prepared.first().repo,
                branch = prepared.first().branch,
                // QA's resting status — where a rework that never started leaves the task too (recordStart).
                returnStatus = PhaseStatus.WAITING_APPROVAL,
                readDirs = listOfNotNull(snapshot?.dir?.toString()),
                promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
            ),
        ) { id, _ ->
            onReworkComplete(id, prepared, lastCommentAt)
        }
    }

    /**
     * Operator-triggered rework of the open main PR on the QA phase. Aborts any running session first
     * (restarts a hung agent), then launches a fresh rework using [comment] as guidance, or — when
     * blank — the latest human Jira comments on the main issue. [repos] narrows it to some of the task's
     * repositories; null/empty or the complete set means every PR-bearing one. Returns whether a session started.
     *
     * The Jira read and the worktrees take seconds, so what this decided is written onto the task as it is afterwards
     * ([recordStart]) rather than by saving the copy loaded before them.
     */
    fun manualRework(
        taskId: UUID,
        comment: String?,
        repos: List<String>? = null,
    ): Boolean {
        val task = taskRepository.findById(taskId).orElseThrow { IllegalArgumentException("Task not found: $taskId") }
        if (!task.phase.isQaPhase) {
            throw IllegalStateException("Manual QA rework is only available in the QA phases (current: ${task.phase})")
        }
        // Resolved before the abort: an unknown repository must not cost the operator a running session.
        val resolved = resolveReworkScope(task, repos, primaryRepo)
        val selected = reposCsvToNames(resolved)
        // A narrowed selection with no PR to rework in it can never start. Say so instead of returning
        // started: false, which reads on the card as "nothing happened" and hides the actual reason.
        // The unscoped case keeps its log-and-skip behaviour — it is the automatic scan's normal quiet path.
        if (selected != null && task.repoTargets.none { it.repo in selected && reworkable(it) }) {
            throw IllegalStateException(
                "None of the selected repositories has an open pull request to rework: ${selected.joinToString(", ")}",
            )
        }
        // Before the abort: a rework the launch gate would refuse — the project's Claude subscription paused, say — must not
        // cost the operator the session that runs. A 409 with the gate's reason. So must one whose end could not ask the
        // reviewers again for want of the GitHub organization.
        agentSessionManager.checkLaunch(task.id!!, task.phase.name)
        GitHubOrgName.require(deliverySettingsResolver)
        // The QA scope is sticky — launchReworkAsOwner and the automatic scan both read it — so a scope
        // persisted for a run that never started would narrow every future automatic rework of this task
        // to repositories nobody is working in, silently and permanently. Nothing started means nothing
        // changed.
        val previousScope = task.reworkRepos
        val pressedIn = task.phase to task.phaseStatus
        task.reworkRepos = resolved
        AuditNote.set(reworkAuditSummary("qa rework", task, task.reworkRepos))
        if (agentSessionManager.isSessionActive(taskId)) {
            agentSessionManager.abortSession(taskId)
        }
        var feedback: DeliveryFeedback? = null
        val comments =
            if (!comment.isNullOrBlank()) {
                val author = SecurityContextHolder.getContext().authentication?.name ?: "operator (manual)"
                val text = comment.trim()
                // Log the operator's comment in the task feedback history so it shows in the Feedback tab.
                // The auto Jira-comment path has no operator text and doesn't log here. The row is added by
                // recordStart, whether the session started or not.
                feedback =
                    DeliveryFeedback(
                        taskId = task.id!!,
                        phase = task.phase,
                        author = author,
                        comment = text,
                        repos = task.reworkRepos,
                    )
                listOf(JiraComment(author = author, created = null, text = text))
            } else {
                fetchHumanComments(task)?.takeLast(3) ?: emptyList()
            }
        if (comments.isEmpty()) {
            throw IllegalStateException("Nothing to rework from — add a comment")
        }
        val started = launchRework(task, comments)
        // The scope was set on this copy for the launch to read; a launch that did not happen leaves it as it was.
        if (!started) task.reworkRepos = previousScope
        recordStart(taskId, started, resolved, feedback, pressedIn)
        return started
    }

    /**
     * What a press of the button leaves on the task as it is once the session has started, or failed to: the operator's
     * comment in the feedback history either way, and then
     * - started: the scope the session runs in, and RUNNING — the session manager's own as the process started, said
     *   again only while the session still runs, so one already over is not written back as running;
     * - not started: the scope as it was, since nothing started means nothing changed, and the task waiting again — but
     *   only a task still as the button found it ([pressedIn]) with nothing running on it: a status somebody set
     *   meanwhile stands.
     */
    private fun recordStart(
        taskId: UUID,
        started: Boolean,
        scope: String?,
        feedback: DeliveryFeedback?,
        pressedIn: Pair<DeliveryPhase, PhaseStatus>,
    ) {
        taskWriter.update(taskId) { fresh ->
            feedback?.let { fresh.feedbackHistory.add(it) }
            val running = agentSessionManager.isSessionActive(taskId)
            if (started) {
                fresh.reworkRepos = scope
                if (fresh.phase == pressedIn.first && running) fresh.phaseStatus = PhaseStatus.RUNNING
            } else if ((fresh.phase to fresh.phaseStatus) == pressedIn && !running) {
                fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        }
    }

    /**
     * Session finished (success only — [AgentSessionManager.startSession] invokes this on success).
     * Detect which targets actually changed (worktree HEAD advanced past the pre-session tip); if any,
     * re-request review + transition Jira to reviewReady + post a summary; else post a "nothing
     * actionable" note and stay in Rework. Always advance the watermark; the task waits again, as the session's own end
     * already set. All of it is written onto the task as it is once GitHub and Jira are done ([QA_REWORK_END]).
     */
    internal fun onReworkComplete(
        taskId: UUID,
        prepared: List<PreparedTarget>,
        lastCommentAt: Instant?,
    ) {
        val task = taskRepository.findById(taskId).orElse(null) ?: return
        // Session callback thread: re-requesting reviewers belongs to the task's owner, like the rest.
        taskGitHubIdentityService.onBehalfOfOwner(task) { finishRework(task, prepared, lastCommentAt) }
    }

    private fun finishRework(
        task: DeliveryTask,
        prepared: List<PreparedTarget>,
        lastCommentAt: Instant?,
    ) {
        val owned = QA_REWORK_END.capture(task)
        val phase = task.phase
        val affected =
            prepared.filter { pt ->
                val post = gitHead(File("$reposBasePath/${pt.workingDir}"))
                post != null && post != pt.preHead
            }

        if (affected.isNotEmpty()) {
            val botLogin = deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "").trim()
            for (pt in affected) {
                val prNumber = pt.prNumber ?: continue
                try {
                    val reviewers = reviewersFor(pt.repo, prNumber, botLogin)
                    if (reviewers.isNotEmpty()) gitHubClient.requestReviewers(org, pt.repo, prNumber, reviewers)
                } catch (e: Exception) {
                    logger.warn { "qa-comment-rework: re-request review failed for ${task.issueKey}/${pt.repo}: ${e.message}" }
                    GitHubAuthTrouble.explain(e, org, pt.repo, TaskGitHubIdentityService.currentTokenOwner())?.let {
                        taskGitHubTroubleService.record(task, "Could not re-request review on the ${pt.repo} pull request. $it", failPhase = false)
                    }
                }
            }
            if (deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)) {
                taskJiraStatusService.moveTo(task, JiraStep.REVIEW_READY)
            }
            val urls = affected.mapNotNull { pt -> task.repoTargets.find { it.repo == pt.repo }?.prUrl }
            reworkFinished(task, "reworked per QA comment. Updated PR(s): ${urls.joinToString(", ")}. Re-requested review.")
        } else {
            reworkFinished(task, "reviewed the QA comment(s); no actionable code change found.")
        }

        if (lastCommentAt != null) task.qaCommentWatermark = lastCommentAt
        // Onto the task as it is once the reviewers, Jira and its comment are done with — never the copy loaded before them.
        taskWriter.update(task.id!!) { fresh ->
            owned.applyChanges(task, fresh)
            // The branch heads moved, so whatever a QA agent last said was about code that is no longer
            // there. Cleared here rather than when the rework starts: a rework that changed nothing leaves
            // the build, and therefore the verdict, exactly as it was.
            if (affected.isNotEmpty() && fresh.clearQaAgentVerdict()) {
                logger.info { "qa-comment-rework: ${task.issueKey} changed — the previous QA agent verdict no longer applies" }
            }
            // The session's own end already set it; said again only for a task still RUNNING here with nothing running
            // on it, so a task somebody started again meanwhile is left as it is.
            if (fresh.phase == phase && fresh.phaseStatus == PhaseStatus.RUNNING && !agentSessionManager.isSessionActive(fresh.id!!)) {
                fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        }
    }

    /** The PR's own reviewers (prior reviewers) minus the bot; falls back to the configured lists. */
    private fun reviewersFor(
        repo: String,
        prNumber: Int,
        botLogin: String,
    ): List<String> {
        val past =
            try {
                // Portal token: who reviewed is the same answer whoever asks, and the rework must not lose
                // its reviewer list to an owner's token that cannot see the repository.
                TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviews(org, repo, prNumber).map { it.user }.distinct() }
            } catch (e: Exception) {
                emptyList()
            }
        // Only reached when the pull request has no reviews at all, which on a QA-stage PR is rare. The
        // backend half of this list is gone — the per-repository map replaced it — and re-requesting from
        // that map here would ask people about a repository they may not have been asked about before, so
        // what is left is the frontend list alone.
        val fallback =
            deliverySettingsResolver
                .getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() }
        return past.ifEmpty { fallback }.distinct().filter { botLogin.isEmpty() || it != botLogin }
    }

    internal fun buildQaCommentReworkPrompt(
        task: DeliveryTask,
        targets: List<PreparedTarget>,
        comments: List<JiraComment>,
        /** The snapshot of the task's sources the session may open; null — as before — none. */
        snapshot: PhaseSnapshot? = null,
        templates: PromptTemplates = templatesOf(task),
    ): String {
        val targetLines =
            targets.joinToString("\n") { t ->
                "- repo ${t.repo}, branch ${t.branch}" + (t.prNumber?.let { " (PR #$it)" } ?: " (no PR)")
            }
        val commentBlock = comments.joinToString("\n\n") { c -> "**${c.author ?: "QA"}**:\n${c.text}" }
        val runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)
        val verify =
            if (runTests) {
                "Run that repo's tests and linter."
            } else {
                "Build what you changed and run that repo's linter — do not write or run tests; CI runs them."
            }
        return """
            You are a Cruise Developer applying QA feedback to an OPEN pull request for ${task.issueKey}.
            The task is in QA and QA left the following comment(s) on the main issue.

            TARGETS (each branch is already checked out and up-to-date in its own directory; siblings for multi-repo):
            $targetLines

            QA COMMENT(S) TO ADDRESS:
            $commentBlock

            RULES:
            1. For each comment, FIRST classify it:
               a. Actionable — asks for a code change, reports a bug, or needs a code-level fix.
               b. Non-actionable — acknowledgements, questions with no code ask, status chatter.
            2. For ACTIONABLE feedback, in the repo(s) that need changes:
               - Make the fix on the CURRENT branch (do NOT create a new branch).
               - $verify
               - Commit: "${task.issueKey}: address QA feedback — <brief description>"
               - Push to origin/<branch> for each repo you changed.
            3. For NON-ACTIONABLE comments: make no change; note "[non-actionable, skipped]" in the summary.
            4. Do NOT open new PRs or branches. Do NOT post comments to Jira (the portal does that).
            5. NO AI attribution, sign-off, or trailer lines in commits.

            OUTPUT SUMMARY (last): which comments were fixed (repo + one line) and which were skipped.
            """.trimIndent() +
            snapshot?.let { "\n\n" + PhasePromptBuilder.buildSourcesPointer(task.issueKey, it) }.orEmpty() +
            PhasePromptBuilder.codeSessionPolicies(runTests, documentsOnBranch = storageTargets.git(), templates = templates)
    }

    /** The prompt templates [task] keeps ([PromptTemplateSource.forTask]) — the code's own in a test that gives none. */
    private fun templatesOf(task: DeliveryTask): PromptTemplates = promptTemplates?.forTask(task) ?: PromptTemplates.BUILT_IN

    private fun isBotComment(c: JiraComment): Boolean = DeliveryBotComment.isBot(c)

    private fun gitHead(dir: File): String? =
        try {
            gitExecutor.run(dir, listOf("rev-parse", "HEAD")).let { if (it.ok) it.output.trim() else null }
        } catch (e: Exception) {
            logger.warn { "qa-comment-rework: rev-parse failed in $dir: ${e.message}" }
            null
        }

    private fun reworkFinished(
        task: DeliveryTask,
        outcome: String,
    ) {
        notifierService?.notify(NotificationEvent(EventType.QA_REWORK_FINISHED, task, mapOf("outcome" to outcome)))
    }

    companion object {
        const val BOT_COMMENT_MARKER = DeliveryBotComment.MARKER
    }
}
