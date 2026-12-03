package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BugStep
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.BugFixReports
import com.synder.cruise.delivery.domain.ApprovalGate
import com.synder.cruise.delivery.domain.BugFixFeedbackSource
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixFeedback
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.dto.BugFixFeedbackInfo
import com.synder.cruise.delivery.dto.BugFixPrInfo
import com.synder.cruise.delivery.dto.BugFixResponse
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryBugFixFeedbackRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.IssueRef
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Automated QA bug-fix flow, driven by [scan] on the jira-sync job: a QA-phase task whose issue is in the "rework" status or has
 * untracked bug sub-tasks gets a serialized Claude session per new bug that picks the repo(s) and opens a fix PR per repo off the task's
 * current branch; the main-PR reviewers are copied onto it. Monitoring and auto-merge are in [monitorFixPrs].
 */
@Service
class DeliveryQaBugfixService(
    private val taskRepository: DeliveryTaskRepository,
    private val bugFixRepository: DeliveryBugFixRepository,
    private val bugFixPrRepository: DeliveryBugFixPrRepository,
    private val bugFixFeedbackRepository: DeliveryBugFixFeedbackRepository,
    private val jiraClient: JiraClient,
    private val gitHubClient: GitHubClient,
    private val agentSessionManager: AgentSessionManager,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val deliveryService: DeliveryService,
    private val workspaceManager: SessionWorkspaceManager,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val jiraImageStore: JiraImageStore,
    private val reviewCommentNoiseFilterService: ReviewCommentNoiseFilterService,
    private val phaseExecutor: PhaseExecutor,
    private val prOpenerAssignerService: PrOpenerAssignerService,
    private val ciFailureDigestService: CiFailureDigestService,
    private val taskWriter: DeliveryTaskWriter,
    private val bugFixReports: BugFixReports,
    private val bugFixWriter: DeliveryBugFixWriter,
    private val sources: SourceSettings,
    /** Null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** The project's prompt templates, for its rules in a fix prompt; null only in tests that build this by hand. */
    private val promptTemplates: PromptTemplateSource? = null,
    /** The bugs of tasks made in Cruise, fixed here as Jira's are; null only in tests that build this by hand. */
    private val cruiseBugsService: CruiseBugsService? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    /** The projects whose fix sessions the launch gate holds back, with why; each said once in the log. */
    private val held = ConcurrentHashMap<UUID, String>()

    /** One project's fix decisions at a time; other projects' side by side. */
    private val locks = BugFixLocks()

    private val org: String
        get() = GitHubOrgName.require(deliverySettingsResolver)

    private val primaryRepo: String
        get() = PrimaryRepo.orderOf(deliverySettingsResolver)

    /**
     * Detection: for each QA-phase task, trigger when the live Jira status equals the "rework" status or the task has bug sub-tasks. New
     * bugs are queued and the serialized worker is poked.
     */
    fun scan() {
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_ENABLED, false)) return
        // Both are the project's own names. With neither named, bug sub-tasks alone start a fix and no merged fix is re-queued.
        val reworkStatus = deliverySettingsResolver.jiraStatus(JiraStep.REWORK)
        val bugReworkStatus = deliverySettingsResolver.bugStatus(BugStep.REWORK)
        val autoRework = deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)

        for (task in taskRepository.findByPhaseIn(PhaseGroup.QA.phases)) {
            val taskId = task.id ?: continue
            // A task made in Cruise has no Jira status: its bugs filed in Cruise trigger it.
            val liveStatus =
                if (!task.inJira) {
                    ""
                } else {
                    try {
                        jiraClient.getIssue(task.issueKey).status
                    } catch (e: Exception) {
                        logger.warn { "qa-bugfix scan: failed to read Jira status for ${task.issueKey}: ${e.message}" }
                        continue
                    }
                }
            val bugs =
                try {
                    deliveryService.acceptanceBugs(taskId)
                } catch (e: Exception) {
                    logger.warn { "qa-bugfix scan: failed to read bugs for ${task.issueKey}: ${e.message}" }
                    continue
                }

            val triggered = (reworkStatus != null && liveStatus.equals(reworkStatus, ignoreCase = true)) || bugs.isNotEmpty()
            if (!triggered) continue
            if (bugs.isEmpty()) {
                logger.info { "qa-bugfix: ${task.issueKey} is in '$liveStatus' but no bug sub-tasks filed yet — waiting" }
                continue
            }
            for (bug in bugs) {
                val existing = bugFixRepository.findByTaskIdAndBugKey(taskId, bug.key)
                if (existing == null) {
                    bugFixWriter.create(DeliveryBugFix(taskId = taskId, bugKey = bug.key, bugSummary = bug.summary))
                    logger.info { "qa-bugfix: queued fix for bug ${bug.key} (task ${task.issueKey})" }
                } else if (
                    existing.status == BugFixStatus.MERGED &&
                    bugReworkStatus != null &&
                    bug.status.equals(bugReworkStatus, ignoreCase = true) &&
                    autoRework
                ) {
                    if (existing.reworkCount >= MAX_AUTO_REWORKS) {
                        logger.warn {
                            "qa-bugfix: auto-rework cap reached for ${bug.key} (${existing.reworkCount}) — use the portal Rework button"
                        }
                        continue
                    }
                    // QA re-tested after the fix merged and sent the bug back: run a fresh attempt.
                    logger.info { "qa-bugfix: ${bug.key} back in rework after a merged fix — auto-requeueing (task ${task.issueKey})" }
                    try {
                        reworkBugFix(taskId, bug.key, comment = null)
                    } catch (e: Exception) {
                        logger.warn { "qa-bugfix: auto-rework failed for ${bug.key}: ${e.message}" }
                    }
                }
            }
        }
        processNext()
    }

    /**
     * A restart kills in-flight fix sessions but leaves their [DeliveryBugFix] rows RUNNING, which jams the serialized queue. Recovered on
     * boot; [checkHungFixes] is the steady-state backstop.
     */
    fun reconcileOnStartup() {
        try {
            reconcileOrphanedRunning()
            sweepStaleScratch()
        } catch (e: Exception) {
            logger.warn { "qa-bugfix startup reconcile failed: ${e.message}" }
        }
    }

    /**
     * Serialized draining, per project: start the project's next pending fix only when none of its fixes runs or is being prepared, and
     * sessions may start ([sessionsHeld]); a paused Claude subscription leaves fixes PENDING, not failed. The pick is made under the
     * project's lock ([BugFixLocks]); the start — Jira, screenshots, worktrees — runs outside it, beside other projects' starts.
     */
    fun processNext() {
        val next = locks.claimNext(::pickNext) ?: return
        var askedMeanwhile = false
        try {
            startFix(next)
        } finally {
            askedMeanwhile = locks.released(next)
        }
        if (askedMeanwhile) processNext()
    }

    /** The project's next fix to start, under its lock ([processNext]); none while one runs or sessions may not start. */
    private fun pickNext(): DeliveryBugFix? {
        reconcileOrphanedRunning()
        if (bugFixRepository.existsByStatus(BugFixStatus.RUNNING)) return null
        val next = bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING) ?: return null
        return next.takeUnless { sessionsHeld(it.taskId) }
    }

    /**
     * Whether the launch gate ([AgentSessionManager.launchRefusal]) or a slot check ([AgentSessionManager.slotRefusal]) would refuse a session
     * for task [taskId]'s fix now. Then nothing is prepared (no Jira read, screenshots, worktree or log line), no attempt is counted, and the
     * next pass asks again silently. The gate's reason is said once per project.
     */
    private fun sessionsHeld(taskId: UUID): Boolean {
        if (agentSessionManager.slotRefusal() != null) return true
        val refusal = agentSessionManager.launchRefusal(taskId, BUGFIX_PHASE_KEY)
        val project = TenantContext.get()?.projectId
        if (refusal == null) {
            project?.let(held::remove)
            return false
        }
        if (project == null || held.put(project, refusal) != refusal) logger.info { "qa-bugfix: no fix session starts — $refusal" }
        return true
    }

    /** The task [pr]'s fix belongs to, whose kept engine the fix's sessions run on; null for a fix that is gone. */
    private fun taskOfFix(pr: DeliveryBugFixPr): UUID? = bugFixRepository.findById(pr.bugFixId).orElse(null)?.taskId

    /**
     * Recovers a RUNNING fix with no live session after a restart: back to MONITORING if it already opened PRs (a CI/review re-run),
     * else PENDING. Treating a PR-having fix as new would record duplicate PRs.
     */
    private fun reconcileOrphanedRunning() {
        for (bf in bugFixRepository.findByStatus(BugFixStatus.RUNNING)) {
            if (!agentSessionManager.isSessionActive(bf.sessionKey)) recoverOrphanedFix(bf)
        }
    }

    /**
     * Recovers one orphaned RUNNING fix (MONITORING if it opened PRs, else PENDING). Shared by the startup reconciler, the drain and the
     * idle-watchdog so no orphan stays RUNNING forever.
     */
    private fun recoverOrphanedFix(bf: DeliveryBugFix) {
        // An attempt that opened pull requests is watched again (a person's merge or close completes it on the next pass); one that opened none
        // runs again.
        val status = if (attemptHasPrs(bf)) BugFixStatus.MONITORING else BugFixStatus.PENDING
        updateFix(bf) { it.status = status }
        logger.info { "qa-bugfix: recovered orphaned RUNNING fix ${bf.bugKey} -> $status" }
    }

    /** Per-attempt scratch dir for downloaded QA screenshots, outside every repo working tree. */
    internal fun scratchDirFor(bugFix: DeliveryBugFix): File = jiraImageStore.dirFor(SCRATCH_ROOT, "${bugFix.bugKey}-r${bugFix.reworkCount}")

    /** Deletes the attempt's scratch dir ([scratchDirFor]), never through a link a session left. */
    internal fun deleteScratch(bugFix: DeliveryBugFix) {
        jiraImageStore.delete(SCRATCH_ROOT, "${bugFix.bugKey}-r${bugFix.reworkCount}")
    }

    /** Downloads the bug's image attachments into the scratch dir; best-effort. */
    internal fun downloadScreenshots(bugFix: DeliveryBugFix): List<String> =
        jiraImageStore.download(bugFix.bugKey, SCRATCH_ROOT, "${bugFix.bugKey}-r${bugFix.reworkCount}").paths

    /** Whether [bugFix]'s bug was filed in Cruise rather than Jira. */
    private fun isCruiseBug(bugFix: DeliveryBugFix): Boolean = cruiseBugsService?.isCruiseBug(bugFix.bugKey) == true

    /** Deletes scratch dirs older than 24h (a crash between download and session). */
    private fun sweepStaleScratch() = jiraImageStore.sweepStale(SCRATCH_ROOT)

    /**
     * Runs [block] as the operator of the fix's parent task: a fix PR belongs to whoever drives the task, not the shared bot. Falls back to
     * the bot's credentials when the task is gone or its operator saved no token.
     */
    private fun <T> asTaskOwner(
        bugFix: DeliveryBugFix,
        block: () -> T,
    ): T {
        val task = taskRepository.findById(bugFix.taskId).orElse(null) ?: return block()
        return taskGitHubIdentityService.onBehalfOfOwner(task, block)
    }

    private fun startFix(bugFix: DeliveryBugFix) {
        val task = taskRepository.findById(bugFix.taskId).orElse(null)
        if (task == null || task.repoTargets.isEmpty()) {
            logger.warn { "qa-bugfix: task ${bugFix.taskId} missing or has no repos — failing fix ${bugFix.bugKey}" }
            updateFix(bugFix) { it.status = BugFixStatus.FAILED }
            return
        }
        // A bug of a task made in Cruise is read from Cruise; any other is a Jira issue.
        val cruiseBug = cruiseBugsService?.issueOf(bugFix.bugKey)
        val bugIssue =
            try {
                cruiseBug ?: jiraClient.getIssue(bugFix.bugKey)
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: failed to load bug ${bugFix.bugKey}: ${e.message}" }
                updateFix(bugFix) { it.status = BugFixStatus.FAILED }
                return
            }
        val sorted = task.targetsSorted(primaryRepo)
        val taskBranch = sorted.first().branch
        val repos = sorted.map { it.repo }
        val fixBranch =
            deliveryService.branchName(bugFix.bugKey, bugIssue.summary) +
                if (bugFix.reworkCount > 0) "-r${bugFix.reworkCount}" else ""
        logger.info { "qa-bugfix: starting fix ${bugFix.bugKey} on branch $fixBranch" }
        val jiraComments =
            if (cruiseBug != null) {
                emptyList()
            } else {
                try {
                    jiraClient.getComments(bugFix.bugKey, max = sources.jira().comments.qaBugfix)
                } catch (e: Exception) {
                    logger.warn { "qa-bugfix: failed to load Jira comments for ${bugFix.bugKey}: ${e.message}" }
                    emptyList()
                }
            }
        val screenshotPaths = if (cruiseBug != null) emptyList() else downloadScreenshots(bugFix)
        val mergedPrs =
            if (bugFix.reworkCount > 0) {
                bugFixPrRepository.findByBugFixId(bugFix.id!!).filter { it.merged }
            } else {
                emptyList()
            }
        val rework =
            if (bugFix.reworkCount > 0) {
                PhasePromptBuilder.ReworkContext(
                    attempt = bugFix.reworkCount,
                    previousPrUrls = mergedPrs.mapNotNull { it.prUrl },
                    previousFixReport = bugFix.fixReport,
                    humanComments =
                        bugFixFeedbackRepository
                            .findByBugFixIdOrderByCreatedAtAsc(bugFix.id!!)
                            .filter { it.source == BugFixFeedbackSource.HUMAN }
                            .takeLast(2)
                            .map { it.comment },
                )
            } else {
                null
            }
        // When the previous attempt merged; a merged row stops being written, so its updatedAt is close to it.
        val newCommentsSince = mergedPrs.mapNotNull { it.mergedAt ?: it.updatedAt }.maxOrNull()

        // One detached worktree per target repo, grouped under the fix branch as siblings. Detached at the task branch tip so it never occupies
        // the branch; the agent cuts the fix branch.
        val sessionWorkingDir =
            try {
                sorted.map { t -> workspaceManager.prepare(t.repo, fixBranch, WorkspaceSpec.DetachedAt(t.branch)) }.first()
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: workspace prepare failed for ${bugFix.bugKey}: ${e.message} — will retry" }
                updateFix(bugFix) { it.status = BugFixStatus.PENDING }
                deleteScratch(bugFix)
                // Worktrees (possibly partial) are kept: the retry's prepare() reuses or repairs them.
                return
            }
        // Read once: the prompt and the exclusion must agree on whether the report rides the fix branch.
        val commitReport = bugFixReports.committedToBranch()
        // The snapshot of the parent task's sources, when its phases read it: the ticket the bug was found against.
        val snapshot = snapshotReadingService?.toRead(task)
        bugFixReports.prepare(bugFix.bugKey, repos, commitReport)

        val templates = templatesOf(bugFix)
        val prompt =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = bugFix.bugKey,
                bugSummary = bugIssue.summary,
                bugDescription = bugIssue.description,
                taskBranch = taskBranch,
                repos = repos,
                fixBranch = fixBranch,
                // Only the repositories this fix touches, from the same map the Review handoff uses.
                reviewersByRepo = reviewersFor(repos),
                reviewersFrontend = deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, ""),
                jiraComments = jiraComments,
                newCommentsSince = newCommentsSince,
                screenshotPaths = screenshotPaths,
                rework = rework,
                // The same switch as the task's own phases.
                runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true),
                commitFixReport = commitReport,
                templates = templates,
            ) + sourcesPointerOf(snapshot, task.issueKey)

        // Onto the row as it is now: the copy the queue handed over is minutes old.
        updateFix(bugFix) { fix ->
            fix.status = BugFixStatus.RUNNING
            fix.bugSummary = bugIssue.summary
        }

        // A fix PR carries the parent task's GitHub identity, so the fix log states which one it got.
        val identity = taskGitHubIdentityService.identityNote(task)
        if (identity.fallbackToBot) logger.warn { "qa-bugfix: ${bugFix.bugKey}: ${identity.text}" }
        appendBugLog(bugFix, identity.text)

        val started =
            asTaskOwner(bugFix) {
                phaseExecutor.startWithSink(
                    ExecutionSpec(
                        kind = ExecutionKind.BUGFIX,
                        taskId = bugFix.taskId,
                        issueKey = bugFix.bugKey,
                        phaseKey = "BugFix",
                        prompt = prompt,
                        workingDir = sessionWorkingDir,
                        repo = repos.firstOrNull(),
                        branch = fixBranch,
                        bugFixId = bugFix.id,
                        readDirs = listOfNotNull(snapshot?.dir?.toString()),
                        promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                    ),
                    BugFixSessionSink(bugFix.id!!, bugFix.sessionKey, sessionWorkingDir),
                    // Screenshots are cleaned on every terminal outcome. The worktree group survives the session for review/CI rounds and retries (warm
                    // node_modules); it is released when the fix merges (maybeCompleteBugFix) or by the startup janitor once its PRs close.
                    cleanup = { _ -> deleteScratch(bugFix) },
                ) { _, success -> onFixFinished(bugFix.id!!, success, taskBranch, fixBranch) }
            }

        if (!started) {
            // Slot busy, missing API key or working dir, or spawn failure: revert to PENDING and retry next scan. The cleanup hook never fires on a
            // false return, so screenshots and worktrees are cleaned here.
            updateFix(bugFix) { it.status = BugFixStatus.PENDING }
            deleteScratch(bugFix)
            logger.info { "qa-bugfix: could not start fix session for ${bugFix.bugKey} (slot busy, CLI missing, or spawn failure) — will retry" }
            return
        }
        // The session is writing its log already: only the start time goes onto the row, and only on a first run.
        updateFix(bugFix) { fix -> if (fix.startedAt == null) fix.startedAt = Instant.now() }
        transitionBug(bugFix, BugStep.FIX_START)
    }

    /**
     * Called when a fix session ends, success or failure, after the slot is released. On success it records one [DeliveryBugFixPr] per PR URL
     * printed and copies that repo's main-PR reviewers. Always pokes [processNext].
     */
    internal fun onFixFinished(
        bugFixId: UUID,
        success: Boolean,
        taskBranch: String,
        fixBranch: String,
    ) {
        val bugFix = bugFixRepository.findById(bugFixId).orElse(null) ?: return
        if (!success) {
            bugFixWriter.update(bugFixId) { it.status = BugFixStatus.FAILED }
            processNext()
            return
        }

        asTaskOwner(bugFix) { recordFixOutcome(bugFix, bugFixId, taskBranch, fixBranch) }
    }

    private fun recordFixOutcome(
        bugFix: DeliveryBugFix,
        bugFixId: UUID,
        taskBranch: String,
        fixBranch: String,
    ) {
        val urls = extractAllPrUrls(bugFix.logOutput)
        val task = taskRepository.findById(bugFix.taskId).orElse(null)
        val botLogin = deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "").trim()
        val existingPrs = bugFixPrRepository.findByBugFixId(bugFixId)
        val existingUrls = existingPrs.mapNotNull { it.prUrl }.toSet()
        val newUrls = urls.filterNot { it in existingUrls }

        for (url in newUrls) {
            val parsed = GitHubPrUrl.parse(url) ?: continue
            bugFixWriter.createPr(
                DeliveryBugFixPr(
                    bugFixId = bugFixId,
                    repo = parsed.repo,
                    fixBranch = fixBranch,
                    baseBranch = taskBranch,
                    prUrl = url,
                    reviewMonitorActive = true,
                ),
            )
            copyMainPrReviewers(task, parsed, botLogin)
            assignFixPrOpener(parsed)
        }

        val hasOpenPrs = existingPrs.any { it.isOpen() }
        // Onto the row as it is now: the monitor may have written the fix's pull requests during the GitHub calls above.
        bugFixWriter.update(bugFixId) { fix ->
            fix.status = if (newUrls.isEmpty() && !hasOpenPrs) BugFixStatus.FAILED else BugFixStatus.MONITORING
            fix.watchdogRestarts = 0
        }
        if (newUrls.isNotEmpty()) {
            // A bug of a task made in Cruise has no issue to comment on: its fix shows on the Bugs tab.
            if (!isCruiseBug(bugFix) && task != null) {
                notifierService?.notify(
                    NotificationEvent(
                        EventType.BUG_FIX_OPENED,
                        task,
                        mapOf("bugKey" to bugFix.bugKey, "prUrls" to newUrls.joinToString(", ")),
                        subject = IssueRef(LinkProvider.JIRA, bugFix.bugKey),
                    ),
                )
            }
            transitionBug(bugFix, BugStep.FIX_PR_OPEN)
            // Never at the cost of the queue: the next bug must still start below.
            try {
                fileFixReport(bugFix, task?.issueKey, bugFixPrRepository.findByBugFixId(bugFixId).filter { it.fixBranch == fixBranch }, fixBranch)
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: could not file the fix report of ${bugFix.bugKey}: ${e.message}" }
            }
        }
        processNext()
    }

    /** Copies the main PR's reviewers (requested and already-reviewed, minus the bot). */
    private fun copyMainPrReviewers(
        task: DeliveryTask?,
        fixPr: ParsedPrUrl,
        botLogin: String,
    ) {
        val mainPr =
            task
                ?.repoTargets
                ?.find { it.repo == fixPr.repo }
                ?.prUrl
                ?.let { GitHubPrUrl.parse(it) } ?: return
        val reviewers =
            try {
                TaskGitHubIdentityService.asPortal {
                    (
                        gitHubClient.getRequestedReviewers(org, fixPr.repo, mainPr.number) +
                            gitHubClient.getPrReviews(org, fixPr.repo, mainPr.number).map { it.user }
                    ).distinct().filter { botLogin.isEmpty() || it != botLogin }
                }
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: failed to read reviewers of ${fixPr.repo} main PR #${mainPr.number}: ${e.message}" }
                return
            }
        if (reviewers.isEmpty()) return
        try {
            gitHubClient.requestReviewers(org, fixPr.repo, fixPr.number, reviewers)
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: failed to set reviewers on fix PR ${fixPr.repo}#${fixPr.number}: ${e.message}" }
            task?.id?.let { taskId ->
                GitHubAuthTrouble.explain(e, org, fixPr.repo, TaskGitHubIdentityService.currentTokenOwner())?.let {
                    taskGitHubTroubleService.recordOn(taskId, "Could not set the reviewers on the ${fixPr.repo} fix pull request. $it")
                }
            }
        }
    }

    /**
     * The fix PR's opener becomes its assignee, under the identity in force. A failure is only logged.
     */
    private fun assignFixPrOpener(fixPr: ParsedPrUrl) {
        try {
            prOpenerAssignerService.assignOpener(org, fixPr.repo, fixPr.number)
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: could not assign the opener on ${fixPr.repo}#${fixPr.number}: ${e.message}" }
        }
    }

    /**
     * Re-queues a non-running (typically FAILED) fix for the Retry button: back to PENDING, keeping the log and original startedAt.
     */
    fun retryBugFix(
        taskId: UUID,
        bugKey: String,
    ): Boolean {
        // A person's Retry the launch gate would refuse is a 409 with its reason, before anything changes.
        agentSessionManager.checkLaunch(taskId, BUGFIX_PHASE_KEY)
        val bf = bugFixRepository.findByTaskIdAndBugKey(taskId, bugKey) ?: return false
        if (bf.status == BugFixStatus.RUNNING) return false
        if (bf.status == BugFixStatus.MERGED) {
            // A merged fix needing another pass is a rework: route through the counter so the next attempt gets a fresh -rN branch.
            return reworkBugFix(taskId, bugKey, comment = null)
        }
        updateFix(bf) { fix ->
            fix.status = BugFixStatus.PENDING
            fix.mergedAt = null
            fix.watchdogRestarts = 0
        }
        // A person pressing Retry resets the review budget of the fix's open PRs, so exhausted attempts do not outlive their cause.
        bf.id?.let { id ->
            bugFixPrRepository.findByBugFixId(id).filter { it.isOpen() }.forEach { openPr ->
                updateRow(openPr) { row ->
                    row.reviewAttempts = 0
                    row.ciFixAttempts = 0
                }
            }
        }
        appendBugLog(bf, "--- retry requested ---")
        deleteClosedAttemptBranches(bf)
        processNext()
        return true
    }

    /**
     * Before a fix whose PRs were all closed unmerged runs again, their branches go: GitHub keeps a closed PR's branch, so the retry's push
     * would be refused or rebased onto rejected commits. Best-effort; a branch that will not go is said in the log.
     */
    private fun deleteClosedAttemptBranches(bf: DeliveryBugFix) {
        val attempt = currentAttempt(bf, bf.id?.let { bugFixPrRepository.findByBugFixId(it) }.orEmpty())
        if (attempt.isEmpty() || attempt.any { !it.closed }) return
        asTaskOwner(bf) {
            attempt.map { it.repo to it.fixBranch }.distinct().forEach { (repo, branch) ->
                try {
                    gitHubClient.deleteBranch(org, repo, branch)
                    appendBugLog(bf, "→ GitHub: deleted $repo:$branch — its pull request was closed, and the retry starts clean")
                } catch (e: Exception) {
                    logger.warn { "qa-bugfix: could not delete $repo:$branch before retrying ${bf.bugKey}: ${e.message}" }
                    appendBugLog(bf, "⚠ GitHub: could not delete $repo:$branch before the retry — ${e.message}")
                }
            }
        }
    }

    /**
     * Re-queues a MERGED fix after QA sent the bug back: bumps the attempt counter (names the -rN branch), resets to PENDING, optionally
     * records the operator's comment as HUMAN feedback. Used by scan(), the Rework button and request-changes on a merged fix.
     */
    fun reworkBugFix(
        taskId: UUID,
        bugKey: String,
        comment: String?,
    ): Boolean {
        agentSessionManager.checkLaunch(taskId, BUGFIX_PHASE_KEY)
        val bf = bugFixRepository.findByTaskIdAndBugKey(taskId, bugKey) ?: return false
        if (bf.status != BugFixStatus.MERGED) {
            throw IllegalStateException("Can only rework a merged fix (status: ${bf.status})")
        }
        // Counted on the row: the attempt number names the next fix branch, -rN.
        val attempt =
            updateFix(bf) { fix ->
                fix.reworkCount += 1
                fix.status = BugFixStatus.PENDING
                fix.mergedAt = null
                fix.watchdogRestarts = 0
                fix.reworkCount
            } ?: return false
        appendBugLog(bf, "--- QA rework #$attempt ---")
        if (!comment.isNullOrBlank()) {
            val author = SecurityContextHolder.getContext().authentication?.name
            bugFixFeedbackRepository.save(DeliveryBugFixFeedback(bf.id!!, BugFixFeedbackSource.HUMAN, author, comment))
        }
        logger.info { "qa-bugfix: rework #$attempt queued for ${bf.bugKey}" }
        processNext()
        return true
    }

    /**
     * Portal "Request Changes" on a bug fix: records HUMAN feedback and re-runs. On a MONITORING fix it reworks the open PR's branch with
     * [comment] in the review prompt, returning false if the single session slot is busy. On a MERGED fix it starts a fresh rework attempt
     * (new -rN branch/PR); true means it was queued.
     */
    fun requestBugFixChanges(
        taskId: UUID,
        bugKey: String,
        comment: String,
    ): Boolean {
        require(comment.isNotBlank()) { "Comment cannot be empty" }
        agentSessionManager.checkLaunch(taskId, BUGFIX_PHASE_KEY)
        val bf =
            bugFixRepository.findByTaskIdAndBugKey(taskId, bugKey)
                ?: throw IllegalStateException("No bug fix for $bugKey")
        if (bf.status == BugFixStatus.MERGED) {
            // The fix already merged, so the change request means QA reopened the bug: run a fresh rework attempt instead of a review session
            // against a merged PR.
            return reworkBugFix(taskId, bugKey, comment)
        }
        if (bf.status != BugFixStatus.MONITORING) {
            throw IllegalStateException("Can only request changes on a fix with an open PR (status: ${bf.status})")
        }
        val pr =
            bf.id?.let { bugFixPrRepository.findByBugFixId(it) }?.firstOrNull { it.isOpen() && it.prUrl != null }
                ?: throw IllegalStateException("No open fix PR to change for $bugKey")
        val author = SecurityContextHolder.getContext().authentication?.name
        appendBugLog(bf, "REQUEST CHANGES by ${author ?: "unknown"}: $comment")
        bugFixFeedbackRepository.save(DeliveryBugFixFeedback(bf.id!!, BugFixFeedbackSource.HUMAN, author, comment))
        // A person stepping in earns the PR a fresh budget: what exhausted the earlier attempts is likely what they fixed.
        updateRow(pr) { row ->
            row.reviewAttempts = 0
            row.ciFixAttempts = 0
        }
        // Marks no comment handled: this session addresses the human comment, not GitHub comments.
        return startReviewSession(pr, pr.reviewCommentsHandled, humanComment = comment)
    }

    /**
     * Idle-watchdog for hung fix sessions. A RUNNING fix idle past the phase-watchdog timeout is killed and reconciled to PENDING or
     * MONITORING (as [reconcileOrphanedRunning]); after [DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS] attempts without progress it is
     * FAILED. Shares the phase-watchdog job's settings.
     */
    fun checkHungFixes() {
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)) return
        val idleTimeoutMs = deliverySettingsResolver.getLong(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, 1_200_000L)
        val maxRestarts = deliverySettingsResolver.getInt(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, 3)
        val now = Instant.now()
        var handled = false

        for (bf in bugFixRepository.findByStatus(BugFixStatus.RUNNING)) {
            val lastProgress = bf.updatedAt ?: bf.startedAt ?: continue
            val idleMs = Duration.between(lastProgress, now).toMillis()
            if (idleMs <= idleTimeoutMs) continue
            // No live session to kill means the fix is orphaned: recover it instead of skipping it forever. A live-but-hung session is aborted
            // and restarted below.
            if (!agentSessionManager.abortSession(bf.sessionKey)) {
                recoverOrphanedFix(bf)
                handled = true
                continue
            }
            val idleMin = idleMs / 60_000
            val note =
                updateFix(bf) { fresh ->
                    if (fresh.status != BugFixStatus.RUNNING) {
                        null // changed under us — don't clobber
                    } else if (fresh.watchdogRestarts >= maxRestarts) {
                        fresh.status = BugFixStatus.FAILED
                        "watchdog: still hung after ${fresh.watchdogRestarts} restart(s) (idle $idleMin min) — giving up; use Retry"
                    } else {
                        fresh.watchdogRestarts += 1
                        fresh.status = if (attemptHasPrs(fresh)) BugFixStatus.MONITORING else BugFixStatus.PENDING
                        "watchdog: no output for $idleMin min — restarting (attempt ${fresh.watchdogRestarts}/$maxRestarts)"
                    }
                } ?: continue
            appendBugLog(bf, note)
            handled = true
        }

        if (handled) processNext()
    }

    /**
     * The configured reviewers of [repos], keyed by repository, matched past a hand-typed key's spaces and case as the Review handoff
     * matches it. Unconfigured repositories are absent.
     */
    private fun reviewersFor(repos: List<String>): Map<String, List<String>> {
        val map = deliverySettingsResolver.getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap())
        return repos
            .mapNotNull { repo ->
                map.entries
                    .firstOrNull { it.key.trim().equals(repo, ignoreCase = true) }
                    ?.value
                    ?.map { it.trim().removePrefix("@") }
                    ?.filter { it.isNotEmpty() }
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { repo to it }
            }.toMap()
    }

    /** Bug-fix state for a task's Bugs tab: each bug with its fix status and fix PR(s). */
    fun bugFixesFor(taskId: UUID): List<BugFixResponse> {
        val bots = deliverySettingsResolver.botLogins()
        return bugFixRepository.findByTaskId(taskId).map { bf ->
            BugFixResponse(
                bugKey = bf.bugKey,
                status = bf.status.name,
                logOutput = bf.logOutput?.takeLast(20000),
                startedAt = bf.startedAt,
                mergedAt = bf.mergedAt,
                updatedAt = bf.updatedAt,
                reworkCount = bf.reworkCount,
                prs =
                    bf.prs.distinctBy { it.prUrl }.map {
                        BugFixPrInfo(
                            repo = it.repo,
                            prUrl = it.prUrl,
                            merged = it.merged,
                            closed = it.closed,
                            approvalCount = it.approvalCount,
                            humanApprovalCount = ApprovalGate.humanCount(it.approvedBy, bots),
                        )
                    },
                feedback =
                    bf.id
                        ?.let { bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(it) }
                        .orEmpty()
                        .map { BugFixFeedbackInfo(it.source.name, it.author, it.comment, it.createdAt) },
                fixReport = bf.fixReport,
            )
        }
    }

    internal fun extractAllPrUrls(log: String?): List<String> =
        if (log == null) {
            emptyList()
        } else {
            PR_URL_REGEX
                .findAll(log)
                .map { it.value }
                .distinct()
                .toList()
        }

    /**
     * Monitors open fix PRs: refreshes approvals; answers new review comments with a serialized session on the fix branch; squash-merges a
     * PR into the task branch at the approval threshold (auto-merge on). A fix becomes MERGED once all its PRs are merged.
     */
    fun monitorFixPrs() {
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_ENABLED, false)) return
        val autoMerge = deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_MERGE, true)
        val threshold = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)
        val bots = deliverySettingsResolver.botLogins()

        for (pr in bugFixPrRepository.findByReviewMonitorActiveTrue()) {
            val parsed = GitHubPrUrl.parse(pr.prUrl) ?: continue
            // Runs on a scheduler thread, so the operator identity comes from the fix's parent task.
            val asOwner: (() -> Unit) -> Unit = { work ->
                bugFixRepository
                    .findById(pr.bugFixId)
                    .orElse(null)
                    ?.let { asTaskOwner(it, work) } ?: work()
            }
            try {
                asOwner {
                    // First what GitHub says of the PR itself: one a person merged or closed, or moved off the task's branch, gets no session or merge;
                    // only its bug's completion is checked below.
                    if (syncPrState(pr, parsed.number) != PrSync.OPEN) return@asOwner
                    // Reads use the portal's token (CI, counts and comments are the same facts for anyone; the owner's token only adds blind spots to an
                    // unattended pass). The merge below stays the owner's, since it has a name on it.
                    val ciState = TaskGitHubIdentityService.asPortal { gitHubClient.getCiState(org, pr.repo, pr.fixBranch) }
                    // A green build gives the next red one a fresh budget of CI-fix sessions.
                    if (ciState == CiState.SUCCESS && pr.ciFixAttempts != 0) updateRow(pr) { it.ciFixAttempts = 0 }
                    readApprovals(pr, parsed.number)
                    val comments = TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviewComments(org, pr.repo, parsed.number) }
                    val totalComments = comments.size
                    val changeRequesters = TaskGitHubIdentityService.asPortal { gitHubClient.changeRequestReviewers(org, pr.repo, parsed.number) }
                    // Serialized with new-bug fixes: only one Claude session runs at a time.
                    val sessionRunning = bugFixRepository.existsByStatus(BugFixStatus.RUNNING)
                    // New is what nobody has handled yet, by id; a fix PR read for the first time is seeded from its count.
                    val handled = HandledReviewComments.handledOn(pr, comments, bugFixWriter)
                    // Templated bot verdicts ask for nothing: consumed here without a session, or they would starve the CI and auto-merge branches.
                    val newComments = comments.filterNot { it.id in handled }
                    // So are the fix sessions' own replies, known by their marker alone.
                    val relevantNew =
                        newComments.filterNot { PortalReplies.isPortalReply(it, prAuthor = null) || reviewCommentNoiseFilterService.isNoise(it) }
                    if (newComments.isNotEmpty() && relevantNew.isEmpty()) {
                        logger.info {
                            "qa-bugfix monitor: ${pr.repo}#${parsed.number}: skipped ${newComments.size} comment(s), the portal's " +
                                "own replies or noise, from ${newComments.map { it.user }.distinct()}"
                        }
                        updateRow(pr) { HandledReviewComments.allHandled(it, comments) }
                    }
                    // Unaddressed comments preempt everything else, but only while the PR has attempts left: comments count as handled only after a
                    // successful session, so without the budget a session that cannot start would keep this branch winning and an approved green PR would
                    // never merge. The budget does NOT loosen the merge gate (green CI, no change requesters).
                    val maxReviewAttempts = deliverySettingsResolver.getInt(DeliverySettingKeys.QA_BUGFIX_MAX_REVIEW_ATTEMPTS, 3)
                    // People's comments an earlier session was given and left without a reply go out again.
                    val stillOwed =
                        OwedReplies.stillOwed(comments, PortalReplies.idsOf(pr.reviewOwedCommentIds), relevantNew, prAuthor = null)
                    val pendingComments = relevantNew + stillOwed
                    val commentsPending = pendingComments.isNotEmpty()
                    val reviewBudgetLeft = pr.reviewAttempts < maxReviewAttempts
                    // Out of attempts with a person still unanswered, they are told once that a person has to answer; the PR may then merge past them.
                    if (!reviewBudgetLeft && stillOwed.isNotEmpty()) giveUpOn(pr, parsed.number, stillOwed)
                    when {
                        // 1. Address new review comments first; reflect a change-request in Jira and re-request review.
                        commentsPending && reviewBudgetLeft -> {
                            // A session the launch gate refuses is no burned attempt; the gate is asked about the engine the fix's task keeps.
                            val fixTaskId = taskOfFix(pr)
                            if (!sessionRunning && fixTaskId != null && !sessionsHeld(fixTaskId)) {
                                if (changeRequesters.isNotEmpty()) {
                                    bugFixRepository.findById(pr.bugFixId).orElse(null)?.let { transitionBug(it, BugStep.CHANGES_REQUESTED) }
                                }
                                val started =
                                    startReviewSession(
                                        pr,
                                        totalComments,
                                        handledIds = comments.map { it.id },
                                        reReviewers = changeRequesters,
                                        newComments = relevantNew,
                                        stillUnanswered = stillOwed,
                                    )
                                // A session that never started is a burned attempt: nothing marks the comments handled, so the branch would
                                // repeat forever. A
                                // session that starts and fails is counted by its callback. One the gate refused (project archived, subscription
                                // paused) burns none and
                                // the bug log says why.
                                if (!started) {
                                    val refusal = agentSessionManager.launchRefusal(fixTaskId, BUGFIX_PHASE_KEY)
                                    if (refusal != null) {
                                        appendBugLog(pr.bugFixId, "review of ${pr.repo} comments not started — $refusal")
                                    } else {
                                        bumpReviewAttempt(pr, maxReviewAttempts, "the review session could not be started")
                                    }
                                }
                            } else if (sessionRunning) {
                                // Transient, not a failed attempt, but said in the log so a busy queue is not mistaken for a stuck PR.
                                logger.info {
                                    "qa-bugfix monitor: ${pr.repo}#${parsed.number}: another fix session is running — " +
                                        "comments deferred to the next pass"
                                }
                            }
                        }
                        // 2. Red CI: fix the build (if enabled). A red or pending PR is never merged.
                        ciState == CiState.FAILURE -> {
                            if (deliverySettingsResolver.prFixCiEnabled() && !sessionRunning && taskOfFix(pr)?.let(::sessionsHeld) == false) {
                                startCiFixWithinBudget(pr, parsed.number)
                            }
                        }
                        // 3. CI green (or none) and enough approvals, at least one human: squash-merge into the task branch. Not limited by the attempt budget;
                        // FAILURE and PENDING fall through to the wait, and one change requester blocks the merge. Bot approvals count but cannot
                        // carry it alone.
                        (ciState == CiState.SUCCESS || ciState == CiState.NONE) &&
                            ApprovalGate.approved(pr.approvalCount, pr.approvedBy, threshold, bots) &&
                            changeRequesters.isEmpty() &&
                            autoMerge -> {
                            try {
                                val note = if (commentsPending) " (${pendingComments.size} review comment(s) unaddressed)" else ""
                                gitHubClient.mergePr(
                                    org,
                                    pr.repo,
                                    parsed.number,
                                    MergeMethod.SQUASH,
                                    "Auto-merge AI bug fix ${pr.fixBranch}$note",
                                )
                                val mergedAt = Instant.now()
                                updateRow(pr) { row ->
                                    row.merged = true
                                    row.mergedAt = mergedAt
                                    row.reviewMonitorActive = false
                                }
                                // A fix landed on the task's branch, so a QA agent's verdict on the build without it is stale and would hide the task
                                // from the agent.
                                staleQaVerdict(pr.bugFixId)
                                // Merging past exhausted comments is stated where a human will see it, not only in a merge title.
                                if (commentsPending) announceUnaddressedComments(pr, parsed.number, pendingComments.size, maxReviewAttempts)
                            } catch (e: Exception) {
                                // A merge the owner's token may not make would retry every cycle; say why on the card, not only in the container log.
                                reportGitHubWriteFailure(pr.bugFixId, pr.repo, e, "merge the fix pull request")
                                throw e
                            }
                        }
                        // Else: CI pending, CI red with auto-fix off, not enough approvals or a change requester all wait, budget or not.
                    }
                    // Only the check's time: what this pass changed went onto the row as it changed, and a whole save of [pr] would undo a session's end.
                    updateRow(pr) { it.lastReviewCheck = Instant.now() }
                }
            } catch (e: Exception) {
                logger.warn { "qa-bugfix monitor: ${pr.repo}#${parsed.number}: ${e.message}" }
            }
            completeSafely(pr.bugFixId)
        }
        // A fix whose last PR settled while a session ran was not MONITORING when its rows were checked, so every pass looks at waiting fixes.
        bugFixRepository.findIdsByStatusIn(WAITING_ON_PRS).forEach { completeSafely(it) }
    }

    /** [maybeCompleteBugFix] for one fix, whose trouble is logged instead of ending the pass for the others. */
    private fun completeSafely(bugFixId: UUID) {
        try {
            maybeCompleteBugFix(bugFixId)
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: could not check whether fix $bugFixId is complete: ${e.message}" }
        }
    }

    /**
     * Re-reads [taskId]'s fix PRs now (open or not, approvals), then the completion check, so a fix whose last PR a person merged leaves for
     * QA at once. Closed ones are read too: a reopened one is watched again. Writes nothing to GitHub. Returns what could not be read, one
     * line per PR.
     */
    fun refreshFixPrs(taskId: UUID): List<String> {
        taskRepository.findById(taskId).orElseThrow { IllegalArgumentException("No task $taskId") }
        val fixIds = bugFixRepository.findByTaskId(taskId).mapNotNull { it.id }
        val prs = fixIds.flatMap { bugFixPrRepository.findByBugFixId(it) }
        if (prs.isEmpty()) return listOf("No bug fix of this task has a pull request yet — nothing to read.")
        val problems = mutableListOf<String>()
        for (pr in prs.filterNot { it.merged }) {
            val parsed = GitHubPrUrl.parse(pr.prUrl)
            if (parsed == null) {
                problems += "${pr.repo}: ${pr.prUrl} is not a pull-request URL."
                continue
            }
            try {
                if (syncPrState(pr, parsed.number) == PrSync.OPEN) {
                    readApprovals(pr, parsed.number)
                    updateRow(pr) { it.lastReviewCheck = Instant.now() }
                }
            } catch (e: Exception) {
                val why = GitHubAuthTrouble.explain(e, org, pr.repo, null) ?: e.message ?: e::class.simpleName
                problems += "${pr.repo} PR #${parsed.number}: could not read it: $why"
                logger.warn { "qa-bugfix refresh: ${pr.repo}#${parsed.number}: ${e.message}" }
            }
        }
        fixIds.forEach { completeSafely(it) }
        return problems
    }

    /** What [syncPrState] found a fix pull request to be. */
    private enum class PrSync { OPEN, SETTLED, RETARGETED }

    /**
     * What GitHub says of fix PR [pr], onto its row:
     * - merged or closed by a person (the portal's own merge settles the row itself): SETTLED, no longer monitored; the caller checks the bug's
     *   completion, which nothing else would notice;
     * - open but no longer against the task's branch: RETARGETED. GitHub moves an open PR to the default branch when its base is deleted, and
     *   merging it there ships an untested fix. The portal stops watching and says so;
     * - open: OPEN, a row marked closed included (reopened, watched again).
     */
    private fun syncPrState(
        pr: DeliveryBugFixPr,
        number: Int,
    ): PrSync {
        val onGitHub = TaskGitHubIdentityService.asPortal { gitHubClient.getPr(org, pr.repo, number) }
        val closedOnGitHub = onGitHub.state.equals("closed", ignoreCase = true)
        return when {
            onGitHub.merged -> {
                val mergedAt = onGitHub.mergedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
                settle(pr, number, merged = true, mergedAt = mergedAt)
                // A fix that landed on the task's branch makes a QA verdict on the build without it stale.
                staleQaVerdict(pr.bugFixId, mergedAt = mergedAt)
                PrSync.SETTLED
            }
            closedOnGitHub -> {
                if (!pr.closed) settle(pr, number, merged = false)
                PrSync.SETTLED
            }
            onGitHub.baseRef != pr.baseBranch -> {
                // Said once: a row no longer watched and no longer marked closed was told about already.
                if (pr.reviewMonitorActive || pr.closed) {
                    updateRow(pr) { row ->
                        row.closed = false
                        row.reviewMonitorActive = false
                        row.lastReviewCheck = Instant.now()
                    }
                    logOnFix(
                        pr,
                        "⚠ GitHub: ${pr.repo}#$number now targets ${onGitHub.baseRef}, not the task's branch ${pr.baseBranch} — " +
                            "the portal no longer merges it; merge or close it yourself",
                    )
                }
                PrSync.RETARGETED
            }
            pr.closed -> {
                reopen(pr, number)
                PrSync.OPEN
            }
            else -> PrSync.OPEN
        }
    }

    /**
     * [pr] merged or closed on GitHub: out of the monitor's hands, said in its fix's log. A merged one keeps [mergedAt], GitHub's time or now.
     */
    private fun settle(
        pr: DeliveryBugFixPr,
        number: Int,
        merged: Boolean,
        mergedAt: Instant? = null,
    ) {
        val landedAt = if (merged) mergedAt ?: Instant.now() else null
        updateRow(pr) { row ->
            // A closed row can come back merged (reopened, then merged): it is merged, not both.
            row.merged = merged
            row.closed = !merged
            if (landedAt != null) row.mergedAt = landedAt
            row.reviewMonitorActive = false
            row.lastReviewCheck = Instant.now()
        }
        logOnFix(pr, "→ GitHub: ${pr.repo}#$number was ${if (merged) "merged" else "closed without merging"} outside the portal")
    }

    /** A closed [pr] somebody reopened: watched again, and a fix that failed for want of it waits on it again. */
    private fun reopen(
        pr: DeliveryBugFixPr,
        number: Int,
    ) {
        updateRow(pr) { row ->
            row.closed = false
            row.reviewMonitorActive = true
            row.lastReviewCheck = Instant.now()
        }
        bugFixWriter.update(pr.bugFixId) { fix -> if (fix.status == BugFixStatus.FAILED) fix.status = BugFixStatus.MONITORING }
        appendBugLog(pr.bugFixId, "→ GitHub: ${pr.repo}#$number was reopened — the portal watches it again")
    }

    /** [line] in the log of [pr]'s fix. */
    private fun logOnFix(
        pr: DeliveryBugFixPr,
        line: String,
    ) = appendBugLog(pr.bugFixId, line)

    /**
     * [change] made to [pr] and to its row as it is now ([DeliveryBugFixWriter.updatePr]). A pass holds [pr] for seconds and a session for
     * minutes; a save of [pr] whole would take back what wrote the row meanwhile. [pr] changes too. A row torn down by a full rework stays gone.
     */
    private fun updateRow(
        pr: DeliveryBugFixPr,
        change: (DeliveryBugFixPr) -> Unit,
    ) {
        change(pr)
        pr.id?.let { bugFixWriter.updatePr(it, change) }
    }

    /** [change] on [bugFix]'s row as it is now ([DeliveryBugFixWriter.update]), never on [bugFix], a copy loaded earlier. */
    private fun <T> updateFix(
        bugFix: DeliveryBugFix,
        change: (DeliveryBugFix) -> T,
    ): T? = bugFix.id?.let { bugFixWriter.update(it, change) }

    /**
     * Who approves [pr] now, onto the row; the first approval (count 0 to above 0) moves the bug to the "reviewActivity" status. Shared by the
     * monitor and Refresh: a Refresh recording the count without the move would leave the monitor no edge to see.
     */
    private fun readApprovals(
        pr: DeliveryBugFixPr,
        number: Int,
    ) {
        val previousApprovals = pr.approvalCount
        val approvers = TaskGitHubIdentityService.asPortal { gitHubClient.approvalLogins(org, pr.repo, number) }
        // Recorded with the count: the merge needs to know whether a human is among them.
        val approvedBy = approvers.joinToString(", ").ifEmpty { null }
        if (approvers.size != pr.approvalCount || approvedBy != pr.approvedBy) {
            updateRow(pr) { row ->
                row.approvalCount = approvers.size
                row.approvedBy = approvedBy
            }
        }
        if (previousApprovals == 0 && pr.approvalCount > 0) {
            bugFixRepository.findById(pr.bugFixId).orElse(null)?.let { transitionBug(it, BugStep.REVIEW_ACTIVITY) }
        }
    }

    /**
     * Records one burned review attempt on [pr] and says so in the bug log, so the stall is visible while it happens. Written here because
     * the rest of the pass may be cut short by an exception.
     */
    private fun bumpReviewAttempt(
        pr: DeliveryBugFixPr,
        max: Int,
        reason: String,
    ) {
        updateRow(pr) { it.reviewAttempts += 1 }
        val attempt = "attempt ${pr.reviewAttempts}/$max"
        val note =
            if (pr.reviewAttempts >= max) {
                "review of ${pr.repo} comments failed ($attempt, $reason) — out of attempts; " +
                    "the pull request may now merge if it is approved and green"
            } else {
                "review of ${pr.repo} comments failed ($attempt, $reason) — will retry"
            }
        appendBugLog(pr.bugFixId, note)
    }

    /** Merging with unanswered comments is stated on the bug and its Jira issue, not just in git. */
    private fun announceUnaddressedComments(
        pr: DeliveryBugFixPr,
        prNumber: Int,
        unaddressed: Int,
        max: Int,
    ) {
        val bugFix = bugFixRepository.findById(pr.bugFixId).orElse(null) ?: return
        val text =
            "$unaddressed review comment(s) on ${pr.repo}#$prNumber could not be addressed after $max attempts; " +
                "merged anyway on ${pr.approvalCount} approval(s) with green CI and no requested changes"
        appendBugLog(bugFix, text)
        if (isCruiseBug(bugFix)) return
        val task = taskRepository.findById(bugFix.taskId).orElse(null) ?: return
        notifierService?.notify(
            NotificationEvent(
                EventType.BUG_FIX_MERGED_WITH_COMMENTS,
                task,
                mapOf(
                    "bugKey" to bugFix.bugKey,
                    "count" to "$unaddressed",
                    "repo" to pr.repo,
                    "prNumber" to "$prNumber",
                    "attempts" to "$max",
                    "approvals" to "${pr.approvalCount}",
                ),
                subject = IssueRef(LinkProvider.JIRA, bugFix.bugKey),
            ),
        )
    }

    /**
     * Forgets the QA agent's verdict on the task this fix belongs to. Reached from the merge, and never throws: a merge that happened must
     * not be undone by a bookkeeping failure.
     */
    private fun staleQaVerdict(
        bugFixId: UUID,
        mergedAt: Instant? = null,
    ) {
        try {
            val taskId = bugFixRepository.findById(bugFixId).orElse(null)?.taskId ?: return
            val cleared =
                taskWriter.update(taskId) { task ->
                    // Unless the verdict came after the merge (given on a build with the fix) or the task is done.
                    val outdated = task.phase != DeliveryPhase.DONE && (mergedAt == null || task.qaAgentResolutionAt?.isBefore(mergedAt) != false)
                    task.issueKey.takeIf { outdated && task.clearQaAgentVerdict() }
                }
            if (cleared != null) {
                logger.info { "qa-bugfix: a fix merged into $cleared — the previous QA agent verdict no longer applies" }
            }
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: could not clear the QA verdict after merging a fix: ${e.message}" }
        }
    }

    /** The pointer to the parent task's snapshot a fix session is given; nothing when there is none. */
    private fun sourcesPointerOf(
        snapshot: PhaseSnapshot?,
        taskKey: String?,
    ): String = if (snapshot == null || taskKey == null) "" else "\n\n" + PhasePromptBuilder.buildSourcesPointer(taskKey, snapshot)

    /**
     * A fix-PR write the token refused lands on the parent task's card (the fix has none, and the task's owner can fix the token). Never
     * fails a phase: it runs on the monitor's schedule.
     */
    private fun reportGitHubWriteFailure(
        bugFixId: UUID,
        repo: String,
        error: Exception,
        what: String,
    ) {
        val explained = GitHubAuthTrouble.explain(error, org, repo, TaskGitHubIdentityService.currentTokenOwner()) ?: return
        val taskId = bugFixRepository.findById(bugFixId).orElse(null)?.taskId ?: return
        taskGitHubTroubleService.recordOn(taskId, "Could not $what in $repo. $explained")
    }

    /**
     * A review session on [pr]'s fix branch. Ending well, it moves the count to [totalComments], as it always did, and marks
     * [handledIds] handled: the comments the pass that started it read; none for a session a person's request started.
     */
    private fun startReviewSession(
        pr: DeliveryBugFixPr,
        totalComments: Int,
        handledIds: List<Long> = emptyList(),
        humanComment: String? = null,
        reReviewers: List<String> = emptyList(),
        newComments: List<GitHubReviewComment> = emptyList(),
        stillUnanswered: List<GitHubReviewComment> = emptyList(),
    ): Boolean {
        val bugFix = bugFixRepository.findById(pr.bugFixId).orElse(null) ?: return false
        val workingDir = prepareFixBranchWorkspace(pr) ?: return false
        val task = taskRepository.findById(bugFix.taskId).orElse(null)
        val snapshot = task?.let { snapshotReadingService?.toRead(it) }
        val templates = templatesOf(bugFix)
        updateFix(bugFix) { it.status = BugFixStatus.RUNNING }
        val started =
            asTaskOwner(bugFix) {
                phaseExecutor.startWithSink(
                    ExecutionSpec(
                        kind = ExecutionKind.BUGFIX,
                        taskId = bugFix.taskId,
                        issueKey = bugFix.bugKey,
                        phaseKey = "BugFix",
                        // [reReviewers] is the set whose CHANGES_REQUESTED stands, so the prompt weighs comments by author without a second GitHub read.
                        prompt =
                            PhasePromptBuilder.buildBugFixReviewPrompt(
                                pr.repo,
                                pr.fixBranch,
                                humanComment,
                                bots = deliverySettingsResolver.botLogins(),
                                blockers = reReviewers,
                                runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true),
                                stillUnanswered = stillUnanswered,
                                templates = templates,
                                documentsOnBranch = bugFixReports.committedToBranch(),
                            ) + sourcesPointerOf(snapshot, task?.issueKey),
                        workingDir = workingDir,
                        repo = pr.repo,
                        branch = pr.fixBranch,
                        bugFixId = bugFix.id,
                        readDirs = listOfNotNull(snapshot?.dir?.toString()),
                        promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                    ),
                    BugFixSessionSink(bugFix.id!!, bugFix.sessionKey, workingDir, BugFixStatus.MONITORING, BugFixStatus.MONITORING),
                    onDone = { _, success ->
                        if (!success) {
                            // The comments stay pending, so this pass bought nothing: count it, or this branch wins every tick.
                            bumpReviewAttempt(
                                pr,
                                deliverySettingsResolver.getInt(DeliverySettingKeys.QA_BUGFIX_MAX_REVIEW_ATTEMPTS, 3),
                                "the session ended without addressing them",
                            )
                        }
                        if (success) {
                            // A session ending is not a person answered: what is owed is read from GitHub.
                            val bots = deliverySettingsResolver.botLogins()
                            val people = (newComments + stillUnanswered).filterNot { c -> bots.any { it.equals(c.user, ignoreCase = true) } }
                            val prNumber = GitHubPrUrl.parse(pr.prUrl)?.number
                            val settled =
                                prNumber?.let {
                                    OwedReplies.settle(
                                        gitHubClient,
                                        org,
                                        pr.repo,
                                        it,
                                        owedBefore = PortalReplies.idsOf(pr.reviewOwedCommentIds),
                                        handed = people,
                                        owedHanded = stillUnanswered.map { c -> c.id }.toSet(),
                                        prAuthor = null,
                                    )
                                }
                            // Onto the row as it is now: [pr] was loaded minutes ago and the monitor has written the row since.
                            updateRow(pr) { row ->
                                row.reviewCommentsHandled = totalComments
                                row.reviewHandledCommentIds = HandledReviewComments.adding(row.reviewHandledCommentIds, handledIds)
                                // The session ran to its end: the budget is for sessions that do not, and starts fresh.
                                row.reviewAttempts = 0
                                if (settled != null) row.reviewOwedCommentIds = PortalReplies.csvOf(settled.owed)
                            }
                            if (settled != null && prNumber != null) {
                                if (settled.owed.isNotEmpty()) {
                                    appendBugLog(
                                        bugFix,
                                        "${settled.owed.size} comment(s) from people on ${pr.repo}#$prNumber got no reply — handed out again",
                                    )
                                }
                                if (settled.givingUp.isNotEmpty()) giveUpOn(pr, prNumber, settled.givingUp)
                            }
                            if (newComments.isNotEmpty()) recordGithubFeedback(pr.bugFixId, newComments)
                            if (reReviewers.isNotEmpty() &&
                                deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)
                            ) {
                                GitHubPrUrl.parse(pr.prUrl)?.let { parsed ->
                                    // A review request shows as coming from somebody, so it is a write and belongs to the task's owner. The wrap must
                                    // be HERE: this callback
                                    // runs on the session's own thread, which does not inherit the launch's thread-local.
                                    asTaskOwner(bugFix) {
                                        try {
                                            gitHubClient.requestReviewers(org, pr.repo, parsed.number, reReviewers)
                                        } catch (e: Exception) {
                                            logger.warn { "qa-bugfix: failed to re-request reviewers on ${pr.repo}#${parsed.number}: ${e.message}" }
                                            reportGitHubWriteFailure(pr.bugFixId, pr.repo, e, "re-request review on the fix pull request")
                                        }
                                    }
                                }
                            }
                        }
                    },
                )
            }
        if (!started) updateFix(bugFix) { it.status = BugFixStatus.MONITORING }
        return started
    }

    /**
     * Tells the people behind [comments] that a person has to answer, as the task's owner, says so in the bug log, and forgets them. A post
     * GitHub refuses lands on the task's card and is forgotten too; keeping it owed would repeat the refusal every pass.
     */
    private fun giveUpOn(
        pr: DeliveryBugFixPr,
        prNumber: Int,
        comments: List<GitHubReviewComment>,
    ) {
        val bugFix = bugFixRepository.findById(pr.bugFixId).orElse(null)
        val tell = { OwedReplies.tellGivingUp(gitHubClient, org, pr.repo, prNumber, comments) }
        val refused = if (bugFix != null) asTaskOwner(bugFix) { tell() } else tell()
        val given = comments.map { it.id }.toSet()
        updateRow(pr) { row -> row.reviewOwedCommentIds = PortalReplies.csvOfIds(PortalReplies.idsOf(row.reviewOwedCommentIds) - given) }
        val told = if (refused.isEmpty()) "the pull request says so" else "telling them on the pull request failed: ${refused.first().second.message}"
        bugFix?.let {
            appendBugLog(
                it,
                "${comments.size} comment(s) from people on ${pr.repo}#$prNumber still have no reply — left for a person to answer; $told",
            )
        }
        refused.firstOrNull()?.let { (_, e) -> reportGitHubWriteFailure(pr.bugFixId, pr.repo, e, "tell a reviewer that a person has to answer") }
    }

    private fun recordGithubFeedback(
        bugFixId: UUID,
        newComments: List<GitHubReviewComment>,
    ) {
        try {
            val authors = newComments.map { it.user }.distinct().joinToString(", ")
            val body = newComments.joinToString(System.lineSeparator() + System.lineSeparator()) { "${it.user}: ${it.body}" }
            bugFixFeedbackRepository.save(
                DeliveryBugFixFeedback(bugFixId, BugFixFeedbackSource.GITHUB, authors.ifBlank { null }, body),
            )
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: failed to record GitHub feedback for $bugFixId: ${e.message}" }
        }
    }

    /**
     * Best-effort: the attempt's report filed where Settings -> Files says and kept on the card, onto the row as it is now. A fix never
     * fails over its report; what could not be filed goes into the log.
     */
    private fun fileFixReport(
        bugFix: DeliveryBugFix,
        taskKey: String?,
        prs: List<DeliveryBugFixPr>,
        fixBranch: String,
    ) {
        val filed = bugFixReports.file(taskKey, bugFix.bugKey, fixBranch, prs.map { it.repo }.distinct())
        filed.report?.let { report -> updateFix(bugFix) { it.fixReport = report } }
        filed.problems.forEach { appendBugLog(bugFix, "⚠ fix report: $it") }
    }

    /**
     * A CI-fix session on [pr], unless this red build has had `delivery.pr-fix-ci-max-attempts` of them: then the log says so once (the count
     * steps one past the limit) and the build is left to a person. A green build, Retry and Request changes reset the count.
     */
    private fun startCiFixWithinBudget(
        pr: DeliveryBugFixPr,
        number: Int,
    ) {
        val max = deliverySettingsResolver.getInt(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, 3)
        when {
            pr.ciFixAttempts < max -> if (startCiFixSession(pr)) updateRow(pr) { it.ciFixAttempts += 1 }
            pr.ciFixAttempts == max -> {
                updateRow(pr) { it.ciFixAttempts = max + 1 }
                logOnFix(
                    pr,
                    "⚠ CI is still failing on ${pr.repo}#$number after $max CI-fix sessions — the portal starts no more; push a " +
                        "fix yourself, or press Retry or Request changes. A green build gives the next red one $max again.",
                )
            }
        }
    }

    /** Spawns a serialized Claude session to fix failing CI on the fix branch (no new branch/PR); true when it started. */
    private fun startCiFixSession(pr: DeliveryBugFixPr): Boolean {
        val bugFix = bugFixRepository.findById(pr.bugFixId).orElse(null) ?: return false
        val workingDir = prepareFixBranchWorkspace(pr) ?: return false
        updateFix(bugFix) { it.status = BugFixStatus.RUNNING }
        appendBugLog(bugFix, "→ CI: failing on ${pr.repo} — starting a fix session")
        // Best-effort: null means the prompt falls back to "go look via gh pr checks".
        val ciDetails = ciFailureDigestService.forBranch(org, pr.repo, pr.fixBranch)
        val templates = templatesOf(bugFix)
        val started =
            asTaskOwner(bugFix) {
                phaseExecutor.startWithSink(
                    ExecutionSpec(
                        kind = ExecutionKind.BUGFIX,
                        taskId = bugFix.taskId,
                        issueKey = bugFix.bugKey,
                        phaseKey = "BugFix",
                        prompt = PhasePromptBuilder.buildCiFixPrompt(pr.repo, pr.fixBranch, ciDetails, templates, bugFixReports.committedToBranch()),
                        workingDir = workingDir,
                        repo = pr.repo,
                        branch = pr.fixBranch,
                        bugFixId = bugFix.id,
                        promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                    ),
                    BugFixSessionSink(bugFix.id!!, bugFix.sessionKey, workingDir, BugFixStatus.MONITORING, BugFixStatus.MONITORING),
                    onDone = { _, _ ->
                        // The next monitor cycle re-checks CI on the new commit.
                    },
                )
            }
        if (!started) updateFix(bugFix) { it.status = BugFixStatus.MONITORING }
        return started
    }

    /**
     * The prompt templates [bugFix]'s task keeps ([PromptTemplateSource.forTask]), its project's when the task is gone, the code's own in a test.
     */
    private fun templatesOf(bugFix: DeliveryBugFix): PromptTemplates {
        val source = promptTemplates ?: return PromptTemplates.BUILT_IN
        return taskRepository.findById(bugFix.taskId).orElse(null)?.let(source::forTask) ?: source.forProject(bugFix.projectId)
    }

    /** Working dir for a session on an open fix PR's branch: a per-fix-branch worktree. Null (after logging) if it cannot be prepared. */
    private fun prepareFixBranchWorkspace(pr: DeliveryBugFixPr): String? =
        try {
            workspaceManager.prepare(pr.repo, pr.fixBranch, WorkspaceSpec.Branch(pr.fixBranch, pr.baseBranch))
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: workspace prepare failed for ${pr.repo}/${pr.fixBranch}: ${e.message}" }
            null
        }

    /**
     * Completes a fix waiting on its PRs once none is open. The current attempt ([currentAttempt]) decides: a merged PR among them means
     * MERGED and the bug moves to QA; none means FAILED. A PR closed beside merged ones was a repository the fix did not need.
     * Waiting means MONITORING or FAILED (the watchdog may give up while PRs stay open and a person may still merge). PENDING or RUNNING is
     * mid-attempt, as is a rework that has opened nothing yet.
     * Jira is left alone for a done task: a late completion must not pull it back to QA. Decided and written under the project's lock
     * ([BugFixLocks]): the monitor and a Refresh can reach the same fix at once and only one may move its bug. The move in Jira and the
     * worktrees' release come after, outside the lock.
     */
    private fun maybeCompleteBugFix(bugFixId: UUID) {
        val completion = locks.withProjectLock { complete(bugFixId) } ?: return
        val bugFix = completion.bugFix
        if (completion.landed) {
            if (completion.taskDone) {
                appendBugLog(
                    bugFix,
                    "→ Jira: ${bugFix.bugKey} left as it is — its task is done",
                )
            } else {
                transitionBug(bugFix, BugStep.FIX_MERGED)
            }
        } else {
            // Retry would cut a fresh fix from the task's branch, which is gone once the task is done.
            val next = if (completion.taskDone) "" else " — Retry runs the fix again"
            appendBugLog(bugFix, "⚠ Every pull request of this fix was closed without merging$next")
        }
        // The fix is over either way: free its worktree group(s), kept alive across rounds for warm node_modules.
        completion.prs.map { it.fixBranch }.distinct().forEach { br ->
            try {
                workspaceManager.releaseGroup(br)
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: workspace release failed for $br: ${e.message}" }
            }
        }
    }

    /** A fix [maybeCompleteBugFix] found complete and wrote so: MERGED when its attempt [landed], else FAILED. */
    private class Completion(
        val bugFix: DeliveryBugFix,
        val prs: List<DeliveryBugFixPr>,
        val landed: Boolean,
        val taskDone: Boolean,
    )

    /** Under the project's lock ([maybeCompleteBugFix]): fix [bugFixId] written MERGED or FAILED once none of its PRs is open; null otherwise. */
    private fun complete(bugFixId: UUID): Completion? {
        val prs = bugFixPrRepository.findByBugFixId(bugFixId)
        if (prs.isEmpty() || prs.any { it.isOpen() }) return null
        val bugFix = bugFixRepository.findById(bugFixId).orElse(null) ?: return null
        if (bugFix.status != BugFixStatus.MONITORING && bugFix.status != BugFixStatus.FAILED) return null
        val attempt = currentAttempt(bugFix, prs)
        if (attempt.isEmpty()) return null
        val landed = attempt.any { it.merged }
        // Already failed and still nothing merged: said when it failed, nothing has changed since.
        if (!landed && bugFix.status == BugFixStatus.FAILED) return null
        val taskDone = taskRepository.findById(bugFix.taskId).orElse(null)?.phase == DeliveryPhase.DONE
        if (landed) {
            // When it landed: the attempt's last merge as GitHub or the portal recorded it, not when this check came round.
            val landedAt = attempt.filter { it.merged }.mapNotNull { it.mergedAt }.maxOrNull() ?: Instant.now()
            bugFixWriter.update(bugFixId) { fix ->
                fix.status = BugFixStatus.MERGED
                fix.mergedAt = landedAt
            }
        } else {
            bugFixWriter.update(bugFixId) { it.status = BugFixStatus.FAILED }
        }
        return Completion(bugFix, prs, landed, taskDone)
    }

    /**
     * The rows of [bugFix]'s current attempt: every row before any rework, then those on rework N's `-rN` branch. By branch, not age: a
     * rework that opened nothing yet has no rows of its own.
     */
    private fun currentAttempt(
        bugFix: DeliveryBugFix,
        prs: List<DeliveryBugFixPr>,
    ): List<DeliveryBugFixPr> = if (bugFix.reworkCount == 0) prs else prs.filter { it.fixBranch.endsWith("-r${bugFix.reworkCount}") }

    /** Whether [bugFix]'s current attempt has opened pull requests, open, merged or closed. */
    private fun attemptHasPrs(bugFix: DeliveryBugFix): Boolean =
        bugFix.id?.let { id -> currentAttempt(bugFix, bugFixPrRepository.findByBugFixId(id)).isNotEmpty() } ?: false

    /**
     * Transitions the QA bug to the status the project named for [step] (if auto Jira transitions are on), matching by destination status; a
     * step with no status moves nothing. The outcome is appended to the bug-fix log.
     */
    private fun transitionBug(
        bugFix: DeliveryBugFix,
        step: BugStep,
    ) {
        val target = deliverySettingsResolver.bugStatus(step) ?: return
        // A bug of a task made in Cruise has its status in Cruise, moved whatever Jira's transitions say.
        if (cruiseBugsService?.moveTo(bugFix.bugKey, target) == true) {
            appendBugLog(bugFix, "→ Cruise: ${bugFix.bugKey} → '$target'")
            return
        }
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)) {
            appendBugLog(bugFix, "→ Jira: skipped move of ${bugFix.bugKey} to '$target' (auto Jira transitions disabled)")
            return
        }
        try {
            jiraClient.transitionToStatus(bugFix.bugKey, target)
            appendBugLog(bugFix, "→ Jira: ${bugFix.bugKey} → '$target'")
        } catch (e: Exception) {
            appendBugLog(bugFix, "⚠ Jira: couldn't move ${bugFix.bugKey} to '$target' — ${e.message}")
            logger.warn { "qa-bugfix: failed to transition bug ${bugFix.bugKey} -> '$target' (${step.key}): ${e.message}" }
        }
    }

    private fun appendBugLog(
        bugFix: DeliveryBugFix,
        line: String,
    ) {
        bugFix.id?.let { appendBugLog(it, line) }
    }

    /** [line] at the end of fix [bugFixId]'s log, written on the row ([DeliveryBugFixRepository.appendLog]). */
    private fun appendBugLog(
        bugFixId: UUID,
        line: String,
    ) {
        bugFixRepository.appendLog(bugFixId, "\n$line\n", Instant.now())
    }

    /** Session sink that writes a bug fix's own status/log, never the parent task's. */
    private inner class BugFixSessionSink(
        private val bugFixId: UUID,
        override val key: UUID,
        override val workingDir: String?,
        private val successStatus: BugFixStatus = BugFixStatus.PR_OPEN,
        private val failureStatus: BugFixStatus = BugFixStatus.FAILED,
    ) : SessionSink {
        override val wsChannelId: String? = null

        override fun onStart() = setStatus(BugFixStatus.RUNNING)

        override fun onStartFailure() = setStatus(failureStatus)

        override fun appendLog(text: String) {
            bugFixRepository.appendLog(bugFixId, text, Instant.now())
        }

        // Move OFF RUNNING so the worker can drain. A new fix is refined to MONITORING/FAILED by onFixFinished; a review re-run rests in MONITORING.
        override fun onFinish(success: Boolean) = setStatus(if (success) successStatus else failureStatus)

        private fun setStatus(status: BugFixStatus) {
            bugFixWriter.update(bugFixId) { it.status = status }
        }
    }

    companion object {
        /** The phase key a fix's session runs under: its engine, and the launch gate's question about it. */
        private const val BUGFIX_PHASE_KEY = "BugFix"

        /** Fixes whose PRs may settle without them: what the end-of-pass sweep checks. */
        private val WAITING_ON_PRS = listOf(BugFixStatus.MONITORING, BugFixStatus.FAILED)

        /** Scratch root for a bug's QA screenshots, one dir per fix attempt. */
        const val SCRATCH_ROOT = ".bugfix-scratch"

        // Safety cap: scan() re-queues the same bug at most this many times, or a silently failing Jira "fixMerged" transition would loop. Manual
        // rework is uncapped.
        private const val MAX_AUTO_REWORKS = 3

        private val PR_URL_REGEX = Regex("""https://github\.com/[^/\s]+/[^/\s]+/pull/\d+""")
    }
}
