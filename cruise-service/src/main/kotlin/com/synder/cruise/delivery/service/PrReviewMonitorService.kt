package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.ApprovalGate
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.AgentDocumentWriter
import com.synder.cruise.delivery.external.ReworkModes
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.PhaseStopLines
import com.synder.cruise.delivery.needshuman.service.PrGrowthGuard
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit
import com.synder.cruise.delivery.needshuman.service.ReviewRounds
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/** Max Claude summary attempts before falling back to a deterministic render. */
private const val REVIEW_DOC_MAX_ATTEMPTS = 3

/** How many of a pull request's paths the scope block names before it says "+N more". */
private const val SCOPE_MAX_FILES = 40

/** Per-field clip for the scope block. */
private const val SCOPE_MAX_TEXT_CHARS = 4_000

/**
 * How long after the last session's last word a local phase between two of its repositories still counts as handing over
 * to the next one (the CLI's `HANDOVER_STALE_MS`).
 */
private val HANDOVER_STALE: Duration = Duration.ofMinutes(5)

/**
 * What the review monitor owns on a task, and so all it writes: what a pass (and the review handoff it retries) reads
 * from GitHub and Jira or decides about the pull requests. Everything else is somebody else's: writing back a copy
 * loaded before the GitHub and Jira calls would undo a session's end, a moved comment watermark or a recorded
 * clarification answer.
 *
 * Per repository, the target is keyed by its pull request too: a target whose pull request was replaced meanwhile
 * (hand-over, rework) gets none of it.
 *
 * The ids of the handled comments are not among these: a pass adds to what the task holds by then
 * ([HandledReviewComments]) and never writes its copy's over it.
 */
internal val REVIEW_MONITOR_FIELDS =
    OwnedFields(
        taskFields =
            listOf(
                DeliveryTask::jiraStatus,
                DeliveryTask::jiraTransitionError,
                DeliveryTask::githubTokenError,
                DeliveryTask::githubTokenErrorAt,
            ),
        targetFields =
            listOf(
                DeliveryRepoTarget::prState,
                DeliveryRepoTarget::prConflicts,
                DeliveryRepoTarget::prUnresolvedThreads,
                DeliveryRepoTarget::prCiState,
                DeliveryRepoTarget::prReviewRounds,
                DeliveryRepoTarget::reviewMonitorActive,
                DeliveryRepoTarget::lastReviewCheck,
                DeliveryRepoTarget::approvalCount,
                DeliveryRepoTarget::approvedBy,
                DeliveryRepoTarget::reviewCommentsHandled,
                DeliveryRepoTarget::reviewDocGenerated,
                DeliveryRepoTarget::reviewDocAttempts,
                DeliveryRepoTarget::reviewDocFromAgent,
                DeliveryRepoTarget::reviewersRequested,
                DeliveryRepoTarget::recommendedReviewers,
                DeliveryRepoTarget::earlyReviewersRequested,
                DeliveryRepoTarget::reviewOwedCommentIds,
                DeliveryRepoTarget::ciFixAttempts,
            ),
        targetKey = { it.repo to it.prUrl },
    )

@Service
class PrReviewMonitorService(
    private val taskRepository: DeliveryTaskRepository,
    private val gitHubClient: GitHubClient,
    // The task row carries only the summary; the description and mapped fields live in Jira, which the agent cannot
    // reach.
    private val jiraPhaseContextReader: JiraPhaseContextReader,
    private val agentSessionManager: AgentSessionManager,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val workspaceManager: SessionWorkspaceManager,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val reviewHandoffService: ReviewHandoffService,
    private val gitExecutor: GitExecutor,
    private val credentialResolver: CredentialResolver,
    private val reviewCommentNoiseFilterService: ReviewCommentNoiseFilterService,
    private val phaseExecutor: PhaseExecutor,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val ciFailureDigestService: CiFailureDigestService,
    private val phaseDocuments: PhaseDocumentWorkspace,
    private val storageTargets: DocumentStorageTargets,
    private val agentDocumentWriter: AgentDocumentWriter,
    private val prStatusReader: PrStatusReader,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val jiraHandoverService: JiraHandoverService,
    /** Whether the task's phases read the snapshot of its sources; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** The project's prompt templates, for its rules in a session's prompt; null only in tests that build this by hand. */
    private val promptTemplates: PromptTemplateSource? = null,
    /** The early reviewers' catch-up before Review; null only in tests that build this by hand. */
    private val earlyReviewersService: EarlyReviewersService? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
    /** The flags that stop a task for a person; null only in tests that build this by hand: nothing stops one. */
    private val needsHumanFlagsService: NeedsHumanFlagsService? = null,
    /** How many review rounds a pull request may have; null only in tests that build this by hand: as many as it likes. */
    private val reviewRoundLimit: ReviewRoundLimit? = null,
    /** Stops a task whose pull request grew past its plan; null only in tests that build this by hand: none is watched. */
    private val prGrowthGuard: PrGrowthGuard? = null,
    /** Reads what an agent's round says it needs a person for; null only in tests that build this by hand. */
    private val phaseStopLines: PhaseStopLines? = null,
    /** Whether a person reviewed a pull request: what moves the issue to the project's review-activity status. */
    private val personReviewActivity: PersonReviewActivity = PersonReviewActivity(gitHubClient, deliverySettingsResolver),
    /** Moves the issue once the review bots are done; null only in tests that build this by hand: it never is. */
    private val reviewBotsDone: ReviewBotsDone? = null,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    /**
     * Sessions the launch gate holds back, by task and what the session would do, with why. Each is said once, in the
     * server's log and the task's.
     */
    private val held = ConcurrentHashMap<Pair<UUID, String>, String>()

    /**
     * The ten-minute pass. Reads the ids of the watched tasks and loads each when its turn comes, so a decision is about
     * the task as it is, not as it was when the job began.
     */
    fun checkActiveReviews() {
        val ids = taskRepository.findIdsUnderReviewWatch()
        if (ids.isEmpty()) return
        logger.info { "Checking PR reviews for ${ids.size} task(s)" }
        for (id in ids) {
            try {
                checkTaskReviewNow(id)
            } catch (e: Exception) {
                logger.warn { "Review check failed for task $id: ${e.message}" }
            }
        }
    }

    private fun checkTaskReviewNow(id: UUID) {
        val task = taskRepository.findById(id).orElse(null) ?: return
        // DONE is terminal; asked again because the task may have been closed since the ids were read.
        if (task.phase == DeliveryPhase.DONE) return
        checkTaskReview(task)
    }

    /**
     * One pass over [task], the copy loaded for it, which is never saved. What the pass reads lands on the task as it is
     * then, and every move and start is decided again on that fresh copy ([MonitorWrites]).
     *
     * Not `@Transactional`: a transaction would hold a connection through every GitHub and Jira call and a worktree's
     * preparation, then flush the stale copy.
     */
    fun checkTaskReview(task: DeliveryTask) {
        // Reads approvals, replies, re-requests reviewers and merges on the task's own PRs, so it runs as the person
        // driving the task, not the shared bot. This is a scheduler thread, hence the wrap here.
        taskGitHubIdentityService.onBehalfOfOwner(task) { reviewPass(task) }
    }

    private fun reviewPass(task: DeliveryTask) {
        val activeTargets = task.repoTargets.filter { it.reviewMonitorActive && it.prUrl != null }
        if (activeTargets.isEmpty()) return

        // Catch-up for the early reviewers before Review; in REVIEW the handoff below asks them first. Writes itself.
        if (task.phase != DeliveryPhase.REVIEW) {
            try {
                earlyReviewersService?.catchUp(task)
            } catch (e: Exception) {
                logger.warn { "Early reviewers catch-up failed for ${task.issueKey}: ${e.message}" }
            }
        }

        // Catch-up for the review handoff, which is otherwise only called on the way into REVIEW: a GitHub or Jira
        // refusal, a restart between the phase move and the handoff, or `updatePhases` landing on REVIEW would leave the
        // reviewers unasked. Idempotent. Repeated runs are why the handoff announces to Jira only from a status the
        // portal set (`announceReadyForReview`).
        if (task.phase == DeliveryPhase.REVIEW) {
            try {
                reviewHandoffService.onReviewEntered(task)
            } catch (e: Exception) {
                logger.warn { "Review handoff catch-up failed for ${task.issueKey}: ${e.message}" }
            }
        }
        // Noted after the handoff, which writes what it changed itself.
        val writes = MonitorWrites(taskWriter, task)

        val org = GitHubOrgName.require(deliverySettingsResolver)
        val autoTransitions = deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)

        // Per-target check: approval count, the review-activity transition, comments. The task's slot is taken by a live session
        // and by a start being prepared alike ([AgentSessionManager.isBusy]): that start's session is not there yet.
        var spawnedSessionForTaskThisCycle = agentSessionManager.isBusy(task.id!!)
        var hasUnhandledComments = false
        // Read once: the comment labels (a bot's opinion weighs differently) and the gate below (a bot's
        // CHANGES_REQUESTED does not hold a task, a person's does) both need it.
        val bots = deliverySettingsResolver.botLogins()
        // Per repository, the people whose CHANGES_REQUESTED still stands. Read after the loop: one blocked pull request
        // holds the whole task.
        val humanBlockers = mutableMapOf<String, List<String>>()
        // Set when a repository's reviews could not be read: the phase holds until a pass can read them ([isSettled]
        // reads a failed call the same way). Not knowing is not permission.
        var blockersUnknown = false
        for (target in activeTargets) {
            val prNumber = PrUrls.numberOf(target.prUrl) ?: continue
            // One read of the pull request serves both PR Info and the settled check. The snapshot is saved with the
            // approvals below, or right away when the pull request is settled.
            val pr = readPr(task, target, prNumber, org)
            val prStatus = applyPrInfo(target, pr, org)
            // A merged or closed pull request is over, whatever the phase says: its target is switched off so the
            // monitor stops polling it, or spawning a CI-fix session on a dead branch.
            if (isSettled(task, target, prStatus.state)) {
                // Written here: this target is skipped from now on, and the card's Merged/Closed must not depend on the
                // rest of the pass.
                writes.flush()
                // A stop about a pull request that is over is over too.
                needsHumanFlagsService?.clearByCruise(task, "its pull request is ${prStatus.state?.name?.lowercase() ?: "over"}") {
                    it.repo == target.repo && it.prNumber == prNumber
                }
                if (prStatus.state == PrState.MERGED) {
                    notifierService?.notify(
                        NotificationEvent(
                            EventType.PR_MERGED,
                            task,
                            mapOf(
                                "repo" to target.repo,
                                "prUrl" to target.prUrl.orEmpty(),
                            ),
                        ),
                    )
                }
                continue
            }
            // A stop about a pull request this repository no longer has — a Full rework opened another — is over.
            needsHumanFlagsService?.clearByCruise(task, "its pull request was replaced") {
                it.repo == target.repo && it.prNumber != null && it.prNumber != prNumber
            }
            // A pull request in Review that grew past its plan stops the task for a person (its first look takes the baseline);
            // how many files it changes, as the read above says, spares GitHub a listing of them while that cannot be growth.
            if (task.phase == DeliveryPhase.REVIEW && prStatus.state == PrState.OPEN) {
                prGrowthGuard?.check(task, org, target.repo, prNumber, pr?.changedFiles)
            }
            // The project's own statuses for these two moments. With none named for review activity there is nowhere to move;
            // a review bot, Cruise or the pull request's author commenting is no review activity.
            val reviewActivityStatus = deliverySettingsResolver.jiraStatus(JiraStep.REVIEW_ACTIVITY)
            val reviewReadyStatus = deliverySettingsResolver.jiraStatus(JiraStep.REVIEW_READY)
            try {
                if (reviewActivityStatus != null &&
                    task.jiraStatus != reviewActivityStatus &&
                    (reviewReadyStatus == null || task.jiraStatus != reviewReadyStatus)
                ) {
                    if (TaskGitHubIdentityService.asPortal { personReviewActivity.seen(org, target.repo, prNumber, pr?.user) }) {
                        if (autoTransitions) {
                            taskJiraStatusService.moveTo(task, reviewActivityStatus)
                        }
                    }
                }
            } catch (_: Exception) {
            }

            try {
                // Under the portal's token, not the owner's: the count is the same fact whoever asks, and a personal
                // token that cannot see the repository would stop the REVIEW gate.
                val approvers = TaskGitHubIdentityService.asPortal { gitHubClient.approvalLogins(org, target.repo, prNumber) }
                target.approvalCount = approvers.size
                // Recorded with the count: the gate needs to know whether a human is among them, and the bot list can
                // change without the approvals changing.
                target.approvedBy = approvers.joinToString(", ").ifEmpty { null }
                target.lastReviewCheck = Instant.now()
                // Written HERE, not by the pass-final write: everything below (worktree, session, phase move) can throw,
                // which would discard the count just read and leave a stale one on the card. The review-doc branch is
                // only reached past the threshold, so the first cycle where the count mattered could lose it.
                writes.flush()
            } catch (e: Exception) {
                logger.warn { "Failed to fetch approvals for ${task.issueKey}/${target.repo}: ${e.message}" }
            }

            // Who is actually blocking this pull request: feeds the per-comment labels and the gate after the loop. A
            // failed read leaves the repository out of the map rather than in it as "nobody blocking": an unreachable
            // GitHub must not read as permission to leave REVIEW.
            val blockers =
                try {
                    TaskGitHubIdentityService.asPortal { gitHubClient.changeRequestReviewers(org, target.repo, prNumber) }
                } catch (e: Exception) {
                    logger.warn { "${task.issueKey}/${target.repo}: could not read change requests: ${e.message}" }
                    null
                }
            if (blockers == null) {
                blockersUnknown = true
            } else {
                humanBlockers[target.repo] = blockers.filterNot { login -> bots.any { it.equals(login, ignoreCase = true) } }
            }

            // Answering comments needs a workspace and a session, and both can fail. Scoped to this target so one broken
            // repository costs neither the other targets their pass nor the approval bookkeeping above.
            var targetHasUnhandledComments = false
            try {
                val outcome =
                    answerNewReviewComments(
                        task,
                        target,
                        prNumber,
                        org,
                        spawnedSessionForTaskThisCycle,
                        bots = bots,
                        blockers = blockers?.toSet() ?: emptySet(),
                        writes = writes,
                        prAuthor = pr?.user,
                    )
                if (outcome.hasUnhandledComments) {
                    hasUnhandledComments = true
                    targetHasUnhandledComments = true
                }
                if (outcome.sessionStarted) spawnedSessionForTaskThisCycle = true
            } catch (e: Exception) {
                // The phase keeps holding if anything below throws: nobody has replied to these comments.
                hasUnhandledComments = true
                targetHasUnhandledComments = true
                logger.warn { "Review-comment pass failed for ${task.issueKey}/${target.repo}: ${e.message}" }
            }

            // Comments first: a red build behind an unanswered comment is usually the comment's subject, and the comment
            // session's push makes CI recheck.
            if (!targetHasUnhandledComments && !spawnedSessionForTaskThisCycle) {
                try {
                    if (maybeFixFailingCi(task, target, org, prStatus.ciState, writes)) spawnedSessionForTaskThisCycle = true
                } catch (e: Exception) {
                    logger.warn { "CI-fix pass failed for ${task.issueKey}/${target.repo}: ${e.message}" }
                }
            }
        }

        // After all per-target updates, check whether every active target hit the approval threshold. Defer the QA
        // transition while comments are unreplied or a session works on review fixes, or the work would be dropped.
        val threshold = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)
        val allApproved = allTargetsApproved(activeTargets, threshold, bots)
        // Said out loud: the approvals are in but all from accounts whose judgement is not trusted, and otherwise the
        // card gives no reason.
        if (!allApproved && allTargetsAtThreshold(activeTargets, threshold)) {
            logger.info {
                "${task.issueKey}: approvals reached $threshold but none of them is human — holding REVIEW"
            }
        }
        // A person who asked for changes and has not taken it back holds the task, however many OTHERS approved. A
        // review bot's block is deliberately not counted: one invented edge case must not strand a task (the same reason
        // its approval releases none, see ApprovalGate).
        val changesRequestedBy = humanBlockers.values.flatten().distinct()
        if (changesRequestedBy.isNotEmpty()) {
            logger.info {
                "${task.issueKey}: holding REVIEW — changes still requested by ${changesRequestedBy.joinToString(", ")}"
            }
        } else if (blockersUnknown) {
            logger.info { "${task.issueKey}: holding REVIEW — could not read whether anyone has requested changes" }
        }
        // An agent's round on another repository counts like a local session, and so does a start being prepared:
        // leaving REVIEW would drop the fixes it is about to push.
        val sessionInFlight =
            agentSessionManager.isBusy(task.id!!) ||
                spawnedSessionForTaskThisCycle ||
                externalAgentDispatchService.hasActiveExternal(task.id!!)
        // The issue follows the review: once the review bots are done with the pull requests, or waited for long enough.
        if (autoTransitions && task.phase == DeliveryPhase.REVIEW) {
            try {
                reviewBotsDone?.check(task, org, activeTargets, owed = hasUnhandledComments || sessionInFlight)
            } catch (e: Exception) {
                logger.warn { "${task.issueKey}: the review bots' moment could not be checked: ${e.message}" }
            }
        }
        // Neither the review summary nor the move is the monitor's on a REVIEW that is not waiting for approval (a Stop
        // leaves it) or one handing over to its next repository.
        val leftAlone = whyLeftAlone(writes.found, task)
        if (allApproved &&
            changesRequestedBy.isEmpty() &&
            !blockersUnknown &&
            !hasUnhandledComments &&
            !sessionInFlight &&
            leftAlone == null &&
            task.phase == DeliveryPhase.REVIEW
        ) {
            // Don't leave REVIEW until every PR-bearing target has its review.md. Before the autopilot check: the
            // document is the phase's deliverable either way, and a hand approval must not find it missing.
            if (ensureReviewDocsThenHold(task, activeTargets, org, threshold, writes)) {
                writes.flush()
                return
            }
            // Where the task goes next, worked out first because it decides whether anything moves. Only QA phases
            // follow REVIEW, so a QA phase or DONE.
            val next = nextAfterReview(task)
            // Two reasons to stop here; the card offers Approve for both.
            //
            // Without the autopilot, approvals do not mean the operator is ready to send the task to QA: approving moves
            // the Jira issue (DeliveryLifecycleService.onReviewApprovedByOperator) while the monitor keeps refreshing
            // counts and comments.
            //
            // And the autopilot never declares a task finished: when REVIEW is the last phase (a dev-tested issue, no QA
            // phases), leaving it closes the task and tells Jira to merge to prod, which stays a person's call.
            if (!task.autopilot || next == DeliveryPhase.DONE) {
                val why = if (!task.autopilot) "autopilot off" else "REVIEW is this task's last phase — closing it is a person's call"
                logger.info {
                    "${task.issueKey}: all ${activeTargets.size} PR(s) reached $threshold+ approvals — " +
                        "waiting for a manual Approve ($why)"
                }
                writes.flush()
                return
            }
            // Past that guard [next] is a QA phase. Watching continues into QA, where QaDeployService stops it once
            // testing begins: reviewers keep commenting while a task waits for a tester.
            logger.info { "${task.issueKey}: all ${activeTargets.size} PR(s) reached $threshold+ approvals — advancing past REVIEW" }
            moveOnFromReview(task, next, writes, autoTransitions)
        } else if (allApproved && task.phase == DeliveryPhase.REVIEW) {
            logger.info {
                "${task.issueKey}: all PRs approved but holding QA transition — " +
                    (leftAlone?.let { "$it; " } ?: "") +
                    "unhandledComments=$hasUnhandledComments sessionInFlight=$sessionInFlight " +
                    "changesRequestedBy=$changesRequestedBy blockersUnknown=$blockersUnknown"
            }
        }

        writes.flush()
    }

    /** The phase after REVIEW in [task]'s own sequence: a QA phase, or DONE when it has none. */
    private fun nextAfterReview(task: DeliveryTask): DeliveryPhase {
        val seq = task.phasesList()
        val idx = seq.indexOf(DeliveryPhase.REVIEW)
        return if (idx >= 0) {
            seq.getOrNull(idx + 1) ?: DeliveryPhase.DONE
        } else {
            seq.firstOrNull { it.isQaPhase } ?: DeliveryPhase.DONE
        }
    }

    /**
     * The monitor's own way out of REVIEW, decided on the pass's copy and acted on with the task as it is now, only
     * while it is still the REVIEW the pass decided about: same status, autopilot on, same next phase, nothing running
     * or being started on it (here or at an agent), no hand-over under way ([handingOver]). Anything else is somebody's
     * decision taken meanwhile (a Stop, an Approve, Request Changes) and stands; the log says why.
     *
     * With the QA hand-over applying to the task, the way out is [JiraHandoverService]: it writes the Jira fields, then makes
     * the move, the issue to [reviewReady] only while auto-transitions are on. With it off — or no Jira issue to write to —
     * the move is made here and Jira follows only a move that was made.
     */
    private fun moveOnFromReview(
        task: DeliveryTask,
        next: DeliveryPhase,
        writes: MonitorWrites,
        autoTransitions: Boolean,
    ) {
        if (jiraHandoverService.appliesTo(task)) {
            handOverFromReview(task, next, writes)
            return
        }
        val decidedOn = task.phaseStatus
        var refusal: String? = null
        val moved =
            writes.write { fresh ->
                refusal = whyNotMovedOn(fresh, decidedOn, next)
                if (refusal != null) return@write false
                fresh.phaseTimings.find { it.phase == DeliveryPhase.REVIEW && it.completedAt == null }?.completedAt = Instant.now()
                fresh.phase = next
                fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
                true
            } == true
        if (!moved) {
            refusal?.let { why ->
                taskLog.append(task.id!!, "\n--- REVIEW → $next not made: $why ---\n")
                logger.info { "${task.issueKey}: REVIEW → $next not made — $why" }
            }
            return
        }
        task.phase = next
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL
        if (autoTransitions) taskJiraStatusService.moveTo(task, JiraStep.REVIEW_READY)
    }

    /** [moveOnFromReview] with the QA hand-over on: the pass's own writes land first, then the hand-over starts. */
    private fun handOverFromReview(
        task: DeliveryTask,
        next: DeliveryPhase,
        writes: MonitorWrites,
    ) {
        val decidedOn = task.phaseStatus
        // "" means the task is still the REVIEW decided about, null that it is gone.
        val refusal =
            when (val checked = writes.write { fresh -> whyNotMovedOn(fresh, decidedOn, next).orEmpty() }) {
                null -> "the task is gone"
                "" -> null
                else -> checked
            }
        val why =
            refusal ?: try {
                jiraHandoverService.start(task.id!!, JiraHandoverTrigger.AUTOPILOT, JiraHandoverService.AUTOPILOT)
                null
            } catch (e: IllegalStateException) {
                e.message ?: "the hand-over could not start"
            }
        if (why != null) {
            taskLog.append(task.id!!, "\n--- REVIEW → $next not made: $why ---\n")
            logger.info { "${task.issueKey}: REVIEW → $next not made — $why" }
        }
    }

    /** Why [fresh] is no longer the REVIEW a move to [next] was decided on, from [decidedOn]; null when it still is. */
    private fun whyNotMovedOn(
        fresh: DeliveryTask,
        decidedOn: PhaseStatus,
        next: DeliveryPhase,
    ): String? {
        val id = fresh.id!!
        return when {
            fresh.phase != DeliveryPhase.REVIEW -> "the task is in ${fresh.phase} now"
            fresh.phaseStatus != decidedOn -> "the task is ${fresh.phaseStatus} now, not $decidedOn"
            !fresh.autopilot -> "the autopilot was turned off"
            needsHumanFlagsService?.isHeld(id) == true -> "it waits for a person"
            nextAfterReview(fresh) != next -> "its phases changed — ${nextAfterReview(fresh)} comes next now"
            agentSessionManager.isBusy(id) -> "a session is running or being started on it"
            externalAgentDispatchService.hasActiveExternal(id) -> "an agent is working on it"
            handingOver(fresh) -> "it is between two repositories, the next one starting"
            else -> null
        }
    }

    /**
     * Why the monitor starts nothing on [task] and moves it nowhere, or null when it may. Only a phase waiting for
     * approval is the monitor's, judged on [found] ([MonitorWrites.found]): FAILED was stopped or failed and stays;
     * PENDING has not run, and a session there would end it WAITING_APPROVAL without its work; RUNNING is a session's or
     * an agent's. Not on the pass's current status: a round handed out on one repository sets it RUNNING while the next
     * repository's round may still go out. Nor a phase [handingOver], nor a task that waits for a person ([NeedsHumanFlagsService]).
     */
    private fun whyLeftAlone(
        found: PhaseStatus,
        task: DeliveryTask,
    ): String? =
        when {
            found != PhaseStatus.WAITING_APPROVAL -> "the task is $found, and only a phase waiting for approval is the monitor's"
            handingOver(task) ->
                "its ${task.phase} is between two repositories: repository ${task.currentRepoIndex + 1} is done and the next one is starting"
            needsHumanFlagsService?.isHeld(task.id!!) == true -> "it waits for a person to let Cruise go on or to take it over"
            else -> null
        }

    /**
     * Whether a session on [task]'s phase would be refused at launch ([AgentSessionManager.launchRefusal]), e.g. the
     * project's Claude subscription paused or the project archived. The monitor then prepares nothing and counts no
     * attempt for [what]; the next pass asks again. Said once per task, [what] and reason, in the server's log and the
     * task's, and again when the reason changes.
     */
    private fun heldBack(
        task: DeliveryTask,
        what: String,
    ): Boolean {
        val id = task.id!!
        val refusal = agentSessionManager.launchRefusal(id, task.phase.name)
        if (refusal == null) {
            held.remove(id to what)
            return false
        }
        if (held.put(id to what, refusal) != refusal) {
            logger.info { "${task.issueKey}: no $what — $refusal" }
            taskLog.append(id, "\n--- No $what for now: $refusal ---\n")
        }
        return true
    }

    /**
     * Whether [task] is a local phase handing over from one repository to the next. Such a phase waits for approval
     * after each session while its end is wrapped up, and an index short of the last repository means another session is
     * about to start in the slot the last one kept. A session the monitor started then would take that slot, and the
     * rest of the phase would never run.
     *
     * The rule is the CLI's `betweenRepos` (not a QA phase, not a REVIEW whose rounds are an agent's, not a phase an
     * agent ran) with its `handingOver` bound: a hand-over that never happened (restart, wrap-up that threw) would leave
     * the task like this for good, so it counts only for [HANDOVER_STALE] after [DeliveryTask.lastActivityAt], and not
     * at all when there is none.
     */
    private fun handingOver(task: DeliveryTask): Boolean {
        if (task.phaseStatus != PhaseStatus.WAITING_APPROVAL || task.phase.isQaPhase) return false
        // How many repositories the run covers; the primary repository's place in their order does not change that.
        if (task.currentRepoIndex >= task.scopedTargets(PrimaryRepo.orderOf(deliverySettingsResolver)).size - 1) return false
        val lastWord = task.lastActivityAt ?: return false
        if (Duration.between(lastWord, Instant.now()) >= HANDOVER_STALE) return false
        return !agentRunsPhase(task)
    }

    /**
     * Whether an agent runs [task]'s phase whole: a REVIEW whose rounds are the implementing agent's, or a phase whose
     * latest run went outside.
     */
    private fun agentRunsPhase(task: DeliveryTask): Boolean {
        val id = task.id!!
        if (task.phase == DeliveryPhase.REVIEW) {
            return phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(id)).external
        }
        return externalAgentDispatchService.lastRunWasExternal(id, task.phase)
    }

    /**
     * Whether [fresh], the task as it is now, is still the task the pass decided to start [what] on: workable at all
     * ([whyLeftAlone]), in the phase and status [task] has, with [target]'s pull request the same one, and no session
     * running or being started. [particular] adds what that start was decided on about the repository. Logs why not; the
     * next pass decides again.
     */
    private fun stillAsDecided(
        task: DeliveryTask,
        fresh: DeliveryTask,
        target: DeliveryRepoTarget,
        writes: MonitorWrites,
        what: String,
        particular: (DeliveryRepoTarget) -> String? = { null },
    ): Boolean {
        val freshTarget = fresh.repoTargets.find { it.repo == target.repo }
        val leftAlone = whyLeftAlone(writes.found, fresh)
        val why =
            when {
                fresh.phase != task.phase -> "the task is in ${fresh.phase} now"
                fresh.phaseStatus != task.phaseStatus -> "the task is ${fresh.phaseStatus} now"
                leftAlone != null -> leftAlone
                agentSessionManager.isBusy(fresh.id!!) -> "a session is running or being started on it"
                freshTarget == null || freshTarget.prUrl != target.prUrl -> "${target.repo} has another pull request now"
                else -> particular(freshTarget)
            }
        if (why != null) logger.info { "${task.issueKey}/${target.repo}: $what not started — $why" }
        return why == null
    }

    /** For a start that answers [target]'s comments: why they are not the ones the pass read any more, or null. */
    private fun commentsAnsweredMeanwhile(
        target: DeliveryRepoTarget,
        fresh: DeliveryRepoTarget,
    ): String? =
        when {
            fresh.reviewHandledCommentIds != target.reviewHandledCommentIds -> {
                val handled = HandledReviewComments.idsOf(fresh.reviewHandledCommentIds).size
                "its comments were taken up meanwhile ($handled handled, the pass read ${HandledReviewComments.idsOf(
                    target.reviewHandledCommentIds,
                ).size})"
            }
            fresh.reviewOwedCommentIds != target.reviewOwedCommentIds ->
                "its unanswered comments were taken up meanwhile"
            else -> null
        }

    /**
     * A local session the pass started on [task] is RUNNING (set by the session manager as the process started). The
     * pass's copy says so for the rest of the pass; the task is told again only while the session still runs, or an
     * already-over session would be written back as running and the idle watchdog would start the phase again. Asked of
     * the live session ([AgentSessionManager.isSessionActive]), not the slot: a session that ended well keeps its slot
     * through its completion.
     */
    private fun sessionStarted(
        task: DeliveryTask,
        writes: MonitorWrites,
    ) {
        val phase = task.phase
        task.phaseStatus = PhaseStatus.RUNNING
        writes.write { fresh ->
            if (fresh.phase == phase && agentSessionManager.isSessionActive(fresh.id!!)) fresh.phaseStatus = PhaseStatus.RUNNING
        }
    }

    /**
     * The end of a session the monitor started, on [fresh], the task as it is then: it waits again, said only for a task
     * still RUNNING in [phase] with nothing running on it. One somebody stopped, moved on or started again meanwhile
     * stays as they left it.
     *
     * A start being prepared counts as started again: its marker ([DeliveryTask.startRequestedAt]) says so, because
     * [AgentSessionManager.isBusy] cannot (this runs in the session's own completion, which still holds its slot).
     */
    private fun backToWaiting(
        fresh: DeliveryTask,
        phase: DeliveryPhase,
    ) {
        if (fresh.phase == phase &&
            fresh.phaseStatus == PhaseStatus.RUNNING &&
            fresh.startRequestedAt == null &&
            !agentSessionManager.isSessionActive(fresh.id!!)
        ) {
            fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
        }
    }

    /**
     * PR Info for the pull requests the monitor no longer watches (mostly a task's in QA), on every pass. Writes only PR
     * Info and Last check; a pull request seen merged or closed is not read again. Each task is loaded when its turn
     * comes, and one failing costs the others nothing.
     */
    fun refreshUnwatchedPrInfo() {
        val ids = taskRepository.findIdsWithUnwatchedOpenPrs()
        if (ids.isEmpty()) return
        val org = GitHubOrgName.require(deliverySettingsResolver)
        for (id in ids) {
            try {
                val task = taskRepository.findById(id).orElse(null) ?: continue
                val owned = REVIEW_MONITOR_FIELDS.capture(task)
                for (target in task.repoTargets.filter { unwatchedAndOpen(it) }) {
                    val prNumber = PrUrls.numberOf(target.prUrl) ?: continue
                    readPrInfo(task, target, prNumber, org)
                }
                if (owned.anyChangeIn(task)) taskWriter.update(id) { fresh -> owned.applyChanges(task, fresh) }
            } catch (e: Exception) {
                logger.warn { "PR Info pass failed for task $id: ${e.message}" }
            }
        }
    }

    /** What [refreshUnwatchedPrInfo] reads: a pull request nobody watches that was not last seen merged or closed. */
    private fun unwatchedAndOpen(target: DeliveryRepoTarget): Boolean =
        !target.reviewMonitorActive && target.prUrl != null && (target.prState == null || target.prState == PrState.OPEN.name)

    /** Reads [target]'s pull request and puts on it what the card shows ([applyPrInfo]); answers the reading. */
    private fun readPrInfo(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
        problems: MutableList<String>? = null,
    ): PrStatus = applyPrInfo(target, readPr(task, target, prNumber, org, problems), org)

    /**
     * Puts on [target] what the card shows about its pull request: PR Info from [pr] (null when unreadable) and Last
     * check when it could be read. Answers the reading.
     */
    private fun applyPrInfo(
        target: DeliveryRepoTarget,
        pr: GitHubPr?,
        org: String,
    ): PrStatus {
        if (pr != null) target.lastReviewCheck = Instant.now()
        val status = prStatusReader.read(org, target.repo, target.branch, pr)
        status.applyTo(target)
        return status
    }

    /**
     * The pull request as GitHub has it now, or null when unreadable. Logged, never thrown. When [problems] is given the
     * failure is also put into words for the person who asked (Refresh). Also the live read behind the card's Merge
     * conflicts ([MergeConflictService]).
     */
    internal fun readPr(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
        problems: MutableList<String>? = null,
    ): GitHubPr? =
        try {
            TaskGitHubIdentityService.asPortal { gitHubClient.getPr(org, target.repo, prNumber) }
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}/${target.repo}: could not read PR #$prNumber: ${e.message}" }
            problems?.let {
                val why = GitHubAuthTrouble.explain(e, org, target.repo, null) ?: readFailureReason(e)
                it += "${target.repo} PR #$prNumber: could not read the pull request: $why"
            }
            null
        }

    /**
     * True when the pull request is merged or closed ([state] as [PrStatusReader] worked it out, so the card and the
     * watch follow one rule); the target is then switched off. A null [state] is not settled: an unreachable GitHub must
     * not end the watch.
     */
    internal fun isSettled(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        state: PrState?,
    ): Boolean {
        val how =
            when (state) {
                PrState.MERGED -> "merged"
                PrState.CLOSED -> "closed"
                else -> return false
            }
        target.reviewMonitorActive = false
        logger.info { "${task.issueKey}/${target.repo}: ${target.prUrl} is $how — stopped watching it" }
        return true
    }

    /** What one target's comment pass tells the caller: whether to hold the phase, and whether it took the slot. */
    private data class CommentPassOutcome(
        val hasUnhandledComments: Boolean,
        val sessionStarted: Boolean,
    )

    /**
     * Red CI on a task PR gets a repair session on the task branch, behind `delivery.pr-fix-ci`. Covers a PR from the
     * moment the portal registers it (end of IMPLEMENT) through REVIEW.
     *
     * Runs only when the target has nothing else to say: comments come first (the caller guards), one session per task,
     * only on a phase waiting for approval ([whyLeftAlone]), never over an in-flight rework or a stopped phase. A PR an
     * external agent owns gets a CI round on that agent's queue ([handCiToAgent]) instead: a local session would race
     * the work the agent's push is about to re-trigger. [ciState] is the reading already taken for PR Info
     * ([PrStatusReader]); null (a failed read) is not a red build, so no fix starts. The session runs as the owner via
     * the executor. Returns true when a session started or a round was queued.
     *
     * The decision is made again on the task as it is once the worktree and the digest are ready ([stillAsDecided]):
     * those take seconds.
     */
    internal fun maybeFixFailingCi(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        org: String,
        ciState: CiState?,
        writes: MonitorWrites = MonitorWrites(taskWriter, task),
    ): Boolean {
        if (!deliverySettingsResolver.prFixCiEnabled()) return false
        // A green build gives the next red one a fresh budget of CI-fix sessions.
        if (ciState == CiState.SUCCESS && target.ciFixAttempts > 0) target.ciFixAttempts = 0
        if (ciState != CiState.FAILURE) return false
        if (whyLeftAlone(writes.found, task) != null) return false
        val executor = phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(task.id!!))
        if (executor.external) return handCiToAgent(task, target, org, executor.agentName, writes)
        if (ciFixBudgetSpent(task, target)) return false
        if (heldBack(task, "CI fix")) return false
        // Before the worktree is touched: preparing it pulls and merges under whatever session took the task meanwhile,
        // or a start being prepared.
        if (agentSessionManager.isBusy(task.id!!)) return false
        // No free slot (the server's or the organization's): nothing is prepared or counted, since the claim would
        // refuse after the worktree and CI digest. The next pass asks again.
        if (agentSessionManager.slotRefusal() != null) return false

        logger.info { "${task.issueKey}/${target.repo}: CI failing on ${target.branch} — starting a fix session" }
        val workingDir = prepareWorkspace(target.repo, target.branch)
        // Best effort: null makes the prompt fall back to "go look via gh pr checks".
        val ciDetails = ciFailureDigestService.forBranch(org, target.repo, target.branch)
        if (writes.write { fresh -> stillAsDecided(task, fresh, target, writes, "a CI fix") } != true) return false
        val phase = task.phase
        val templates = templatesOf(task)
        val started =
            phaseExecutor.startForTask(
                ExecutionSpec(
                    kind = ExecutionKind.REVIEW_REWORK,
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    phaseKey = task.phase.name,
                    prompt =
                        PhasePromptBuilder.buildCiFixPrompt(
                            target.repo,
                            target.branch,
                            ciDetails,
                            templates,
                            documentsOnBranch = storageTargets.git(),
                        ),
                    workingDir = workingDir,
                    repo = target.repo,
                    branch = target.branch,
                    // The only status the monitor starts a session from (whyLeftAlone): a lost one leaves the task there.
                    returnStatus = PhaseStatus.WAITING_APPROVAL,
                    promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                ),
            ) { taskId, _ ->
                try {
                    // The push re-runs CI; the next monitor cycle re-checks it on the new commit.
                    taskWriter.update(taskId) { fresh -> backToWaiting(fresh, phase) }
                } catch (e: Exception) {
                    logger.warn { "Post-CI-fix bookkeeping failed for $taskId: ${e.message}" }
                }
            }
        if (started) {
            target.ciFixAttempts += 1
            sessionStarted(task, writes)
        }
        return started
    }

    /**
     * Whether [target]'s pull request has had its `delivery.pr-fix-ci-max-attempts` CI-fix sessions for this red build,
     * none making it green. Said once in the task's log (the count steps one past the limit) and left to a person: a
     * session that keeps failing on one build costs a slot and credit every pass. A green build resets the count, and so
     * does Request Changes on the repository.
     */
    private fun ciFixBudgetSpent(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): Boolean {
        val max = deliverySettingsResolver.getInt(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, 3)
        if (target.ciFixAttempts < max) return false
        if (target.ciFixAttempts == max) {
            target.ciFixAttempts = max + 1
            taskLog.append(
                task.id!!,
                "\n⚠ CI is still failing on ${target.repo} after $max CI-fix sessions — the portal starts no more; push a fix " +
                    "yourself or use Request Changes, which gives it $max again, as a green build does.\n",
            )
        }
        return true
    }

    /**
     * A red build on a pull request an external agent owns: a round of fixes for that agent with the failure digest as
     * its request, one per head commit so it is not asked every ten minutes about the same commit. Queued on the task as
     * it is now, only while still as the pass found it.
     */
    private fun handCiToAgent(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        org: String,
        requiredAgent: String?,
        writes: MonitorWrites,
    ): Boolean {
        if (externalAgentDispatchService.hasOpenWorkOn(task.id!!, target.repo)) return false
        val head =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.getBranchSha(org, target.repo, target.branch) }
            } catch (e: Exception) {
                logger.warn { "${task.issueKey}/${target.repo}: could not read the head of ${target.branch}: ${e.message}" }
                return false
            }
        if (externalAgentDispatchService.lastCiRoundHeadSha(task.id!!, target.repo) == head) return false
        val digest = ciFailureDigestService.forBranch(org, target.repo, target.branch)
        val text = digest ?: "CI is failing on ${target.branch} (${head.take(12)}) — read the failing checks on the pull request and fix them."
        val scope = taskScopeBlock(task, target, PrUrls.numberOf(target.prUrl) ?: 0, org)
        // Queued inside the write that decided it, on the task as it is, which it sets RUNNING: no session here does that.
        val queued =
            writes.write { fresh ->
                if (!stillAsDecided(task, fresh, target, writes, "a CI round") { workOpenOn(fresh, it) }) return@write false
                externalAgentDispatchService.dispatchReviewRound(
                    fresh,
                    target.repo,
                    target.branch,
                    feedback = AgentFeedback(source = FeedbackSource.CI, text = text, scope = scope, ciHeadSha = head, requestedAt = Instant.now()),
                    requiredAgent = requiredAgent,
                )
                fresh.phaseStatus = PhaseStatus.RUNNING
                true
            } == true
        if (!queued) return false
        task.phaseStatus = PhaseStatus.RUNNING
        logger.info { "${task.issueKey}/${target.repo}: CI failing on ${head.take(12)} — handed to the agent as a CI round" }
        return true
    }

    /** For an agent's round: why [target]'s repository already has work out with an agent, or null. */
    private fun workOpenOn(
        fresh: DeliveryTask,
        target: DeliveryRepoTarget,
    ): String? =
        if (externalAgentDispatchService.hasOpenWorkOn(fresh.id!!, target.repo)) "${target.repo} has work out with an agent already" else null

    /**
     * Answers this target's new review comments with a session on its branch, unless the task's single session slot is
     * taken this cycle (sessions are keyed by task id). Comments nobody has replied to hold the phase whether or not a
     * session could start: that is the caller's cue, and it stays true when this throws.
     *
     * The session or the agent's round is decided again on the task as it is once the worktree and prompt are ready
     * ([stillAsDecided]); comments another session's end marked answered meanwhile are not handed out twice.
     */
    private fun answerNewReviewComments(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
        sessionSlotTaken: Boolean,
        bots: Set<String>,
        blockers: Set<String>,
        writes: MonitorWrites,
        prAuthor: String?,
    ): CommentPassOutcome {
        val comments =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviewComments(org, target.repo, prNumber) }
            } catch (_: Exception) {
                // Answers still owed hold Review through a read that failed, as they hold it when read.
                return CommentPassOutcome(
                    hasUnhandledComments = PortalReplies.idsOf(target.reviewOwedCommentIds).isNotEmpty(),
                    sessionStarted = false,
                )
            }
        // The pull request's review rounds, from its comments: PR Info shows them, and at their limit no new round starts.
        val rounds = ReviewRounds.count(comments, prAuthor) { reviewCommentNoiseFilterService.isNoise(it) }
        target.prReviewRounds = rounds
        val owed = PortalReplies.idsOf(target.reviewOwedCommentIds)
        // New is what nobody has handled yet, by id; a pull request read for the first time is seeded from its count.
        val handled = HandledReviewComments.handledOn(target, comments, writes)
        val newComments = comments.filterNot { it.id in handled }
        if (newComments.isEmpty() && owed.isEmpty()) return CommentPassOutcome(hasUnhandledComments = false, sessionStarted = false)
        // The portal's own replies come back with every read, and a session handed them would answer itself: consumed
        // here like the noise below.
        val fromReviewers = newComments.filterNot { PortalReplies.isPortalReply(it, prAuthor) }
        if (fromReviewers.size < newComments.size) {
            logger.info {
                "${task.issueKey}/${target.repo}: ${newComments.size - fromReviewers.size} new comment(s) are the portal's own replies"
            }
        }
        // Templated bot verdicts ("Final recommendation ... APPROVE", quality-gate reports) ask for nothing: dropped
        // HERE, before they cost a session that would conclude "non-actionable" and hold the REVIEW to QA move.
        val relevant = fromReviewers.filterNot { reviewCommentNoiseFilterService.isNoise(it) }
        if (relevant.size < fromReviewers.size) {
            val skipped = fromReviewers - relevant.toSet()
            logger.info {
                "${task.issueKey}/${target.repo}: skipped ${skipped.size} noise comment(s) " +
                    "from ${skipped.map { it.user }.distinct()} (ids ${skipped.map { it.id }})"
            }
        }
        // People's comments an earlier session was given and left unanswered go out again (OwedReplies).
        val stillOwed = OwedReplies.stillOwed(comments, owed, relevant, prAuthor)
        val handOut = relevant + stillOwed
        if (handOut.isEmpty()) {
            // Consumed without a session.
            HandledReviewComments.consumedOn(target, comments, writes)
            return CommentPassOutcome(hasUnhandledComments = false, sessionStarted = false)
        }
        // Not answered nor marked answered on a task the monitor leaves alone (stopped, or handing over to its next
        // repository): they hold the phase until a later pass. Asked before anything is read or prepared.
        whyLeftAlone(writes.found, task)?.let { why ->
            logger.info { "${task.issueKey}/${target.repo}: ${handOut.size} review comment(s) wait — $why" }
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)
        }
        // A pull request that had every round it may stops the task for a person; its comments wait for them.
        val allowedRounds = reviewRoundLimit?.allowed(task.id!!, target.repo, prNumber)
        if (allowedRounds != null && reviewRoundLimit?.reached(task, org, target.repo, prNumber, rounds, allowedRounds) == true) {
            logger.info { "${task.issueKey}/${target.repo}: ${handOut.size} review comment(s) wait — the review round limit is reached" }
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)
        }
        // External executor: hand the rework to the agent machine (it claims it via /api/agent/review/available), so no
        // local slot is needed. Comments are NOT marked handled here but when the result lands (completeExternalRework).
        // Asked of the policy, not the global switch: the agent that wrote the code answers for it.
        val executor =
            phaseExecutorPolicyService.reviewReworkExecutor(
                task,
                ranImplement = externalAgentDispatchService.lastExternalImplementer(task.id!!),
            )
        if (executor.external) {
            // Owed answers come from local sessions only; an agent is handed new comments, never an empty round.
            if (relevant.isEmpty()) {
                HandledReviewComments.consumedOn(target, comments, writes)
                return CommentPassOutcome(hasUnhandledComments = false, sessionStarted = false)
            }
            if (!externalAgentDispatchService.hasOpenWorkOn(task.id!!, target.repo)) {
                // The same two facts the local prompt labels each comment with, plus the scope: an external agent judges
                // by them, and its rework lands on the same pull request.
                val scope = taskScopeBlock(task, target, prNumber, org)
                val entries =
                    relevant.map {
                        val isBot = bots.any { bot -> bot.equals(it.user, ignoreCase = true) }
                        mapOf(
                            "id" to it.id,
                            "author" to it.user,
                            "file" to it.path,
                            "body" to it.body,
                            "isBot" to isBot,
                            "weight" to
                                if (!isBot && blockers.any { b -> b.equals(it.user, ignoreCase = true) }) {
                                    "BLOCKING"
                                } else {
                                    "ADVISORY"
                                },
                        )
                    }
                // Queued inside the write that decided it, on the task as it is, which it sets RUNNING: no session here
                // does that.
                val queued =
                    writes.write { fresh ->
                        val decided =
                            stillAsDecided(task, fresh, target, writes, "a round of review fixes") {
                                workOpenOn(fresh, it) ?: commentsAnsweredMeanwhile(target, it)
                            }
                        if (!decided) return@write false
                        externalAgentDispatchService.dispatchReviewRound(
                            fresh,
                            target.repo,
                            target.branch,
                            feedback =
                                AgentFeedback(
                                    source = FeedbackSource.PR_COMMENTS,
                                    comments = entries,
                                    scope = scope,
                                    requestedAt = Instant.now(),
                                    previous = ReworkModes.previousRequests(fresh, null),
                                    round = allowedRounds?.let { rounds + 1 },
                                    maxRounds = allowedRounds,
                                ),
                            requiredAgent = executor.agentName,
                            commentIds = comments.map { it.id },
                        )
                        fresh.phaseStatus = PhaseStatus.RUNNING
                        true
                    } == true
                if (queued) {
                    task.phaseStatus = PhaseStatus.RUNNING
                    logger.info {
                        "${task.issueKey}/${target.repo}: review comments handed to " +
                            (executor.agentName?.let { "agent \"$it\"" } ?: "whichever agent claims them")
                    }
                }
            }
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = true)
        }
        // A session somebody else started meanwhile, or a start being prepared, counts like one this pass started: the
        // worktree is theirs.
        if (sessionSlotTaken || agentSessionManager.isBusy(task.id!!)) {
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)
        }
        // Unanswered and unmarked, they hold the phase for a pass whose session may start.
        if (heldBack(task, "answer to its review comments")) {
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)
        }
        // Likewise while no slot is free (the server's or the organization's), with no worktree prepared.
        if (agentSessionManager.slotRefusal() != null) {
            return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)
        }

        logger.info {
            "${task.issueKey}/${target.repo} has ${relevant.size} new review comment(s)" +
                (if (stillOwed.isEmpty()) "" else " and ${stillOwed.size} still unanswered") + " — spawning Claude"
        }
        val sessionWorkingDir = prepareWorkspace(target.repo, target.branch)

        // The snapshot of the task's sources, when its phases read it: a comment may need the ticket in full.
        val snapshot = snapshotReadingService?.toRead(task)
        val templates = templatesOf(task)
        val prompt =
            buildReviewResponsePrompt(
                task,
                target,
                prNumber,
                commentSummary = labelledComments(handOut, bots, blockers, owedIds = stillOwed.map { it.id }.toSet()),
                scopeBlock =
                    taskScopeBlock(task, target, prNumber, org) +
                        snapshot?.let { "\n\n" + PhasePromptBuilder.buildSourcesPointer(task.issueKey, it) }.orEmpty() +
                        personNotes(task),
                templates = templates,
                roundLine = allowedRounds?.let { ReviewRoundLimit.line(rounds + 1, it) },
            )
        val decided =
            writes.write { fresh ->
                stillAsDecided(task, fresh, target, writes, "a review-comment session") { commentsAnsweredMeanwhile(target, it) }
            } == true
        if (!decided) return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = false)

        val phase = task.phase
        val prUrl = target.prUrl
        val commenters = relevant.map { it.user }
        val people = handOut.filterNot { c -> bots.any { it.equals(c.user, ignoreCase = true) } }
        val started =
            phaseExecutor.startForTask(
                ExecutionSpec(
                    kind = ExecutionKind.REVIEW_REWORK,
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    phaseKey = task.phase.name,
                    prompt = prompt,
                    workingDir = sessionWorkingDir,
                    repo = target.repo,
                    branch = target.branch,
                    // The only status the monitor starts a session from (whyLeftAlone): a lost one leaves the task there.
                    returnStatus = PhaseStatus.WAITING_APPROVAL,
                    readDirs = listOfNotNull(snapshot?.dir?.toString()),
                    promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                ),
            ) { taskId, _ ->
                val owedAnswers = OwedAnswers(before = owed, handed = people, handedOwed = stillOwed.map { it.id }.toSet(), prAuthor = prAuthor)
                onCommentSessionEnd(taskId, phase, target.repo, prUrl, prNumber, org, handled = comments, commenters, owedAnswers)
            }
        if (started) sessionStarted(task, writes)
        return CommentPassOutcome(hasUnhandledComments = true, sessionStarted = started)
    }

    /** What a review-comment session was handed, for settling at its end what is owed to people (OwedReplies). */
    private data class OwedAnswers(
        val before: Set<Long>,
        val handed: List<GitHubReviewComment>,
        val handedOwed: Set<Long>,
        val prAuthor: String?,
    )

    /**
     * The end of a review-comment session, on the task as it is then: the comments it was given are answered (on the
     * pull request they were left on, not one that replaced it) and the commenters are asked to look again. [handled] is
     * the pull request as the pass that started the session read it: every comment of it is handled now.
     *
     * "Answered" is read from GitHub, not from the session having ended: a session can agree, fail to push, defer its
     * reply and exit cleanly. A person's comment still without a portal reply is owed and goes to the next session; one
     * already owed had its second session, so the pull request is told a person has to answer and the task log says so.
     */
    private fun onCommentSessionEnd(
        taskId: UUID,
        phase: DeliveryPhase,
        repo: String,
        prUrl: String?,
        prNumber: Int,
        org: String,
        handled: List<GitHubReviewComment>,
        commenters: List<String>,
        owedAnswers: OwedAnswers,
    ) {
        try {
            // Read before the write: slow work first, then the result on a fresh copy.
            val settled =
                OwedReplies.settle(
                    gitHubClient,
                    org,
                    repo,
                    prNumber,
                    owedAnswers.before,
                    owedAnswers.handed,
                    owedAnswers.handedOwed,
                    owedAnswers.prAuthor,
                )
            val task =
                taskWriter.update(taskId) { fresh ->
                    backToWaiting(fresh, phase)
                    val target = fresh.repoTargets.find { it.repo == repo && it.prUrl == prUrl } ?: return@update null
                    HandledReviewComments.allHandled(target, handled)
                    // A round the agent's review.md does not cover: the summary at the end of Review is the portal's again.
                    target.reviewDocFromAgent = false
                    if (settled != null) target.reviewOwedCommentIds = PortalReplies.csvOf(settled.owed)
                    fresh
                } ?: return
            if (settled != null) settleOwedAnswers(task, org, repo, prNumber, settled)
            // A round whose change departs from the plan, or that cannot go on without a person, stops the task.
            phaseStopLines?.afterLocalRound(task, repo)
            rerequestAfterRework(task, repo, prNumber, org, commenters)
        } catch (e: Exception) {
            logger.warn { "Post-review-response failed for $taskId: ${e.message}" }
        }
    }

    /** What people wrote when they let Cruise go on past a stop of [task] — the round's agent keeps it in mind; none: nothing. */
    private fun personNotes(task: DeliveryTask): String {
        val notes = needsHumanFlagsService?.continueNotes(task.id!!).orEmpty()
        if (notes.isEmpty()) return ""
        return "\n\nA PERSON LET CRUISE GO ON PAST A STOP OF THIS TASK, AND NOTED — keep it in mind:\n" +
            notes.joinToString("\n") { "- $it" }
    }

    /** Says in the task log what is owed again, and tells the people given up on — as the task's owner, like any write. */
    private fun settleOwedAnswers(
        task: DeliveryTask,
        org: String,
        repo: String,
        prNumber: Int,
        settled: OwedReplies.Settled,
    ) {
        if (settled.owed.isNotEmpty()) {
            val which = settled.owed.joinToString(", ") { OwedReplies.linkTo(org, repo, prNumber, it) }
            taskLog.append(task.id!!, "\n--- ${settled.owed.size} comment(s) from people got no reply in $repo — handed out again: $which ---\n")
        }
        if (settled.givingUp.isEmpty()) return
        val refused =
            taskGitHubIdentityService.onBehalfOfOwner(
                task,
            ) { OwedReplies.tellGivingUp(gitHubClient, org, repo, prNumber, settled.givingUp) }
        val which = settled.givingUp.joinToString(", ") { OwedReplies.linkTo(org, repo, prNumber, it) }
        val told = if (refused.isEmpty()) "the pull request says so" else "telling them on the pull request failed: ${refused.first().second.message}"
        taskLog.append(
            task.id!!,
            "\n--- ${settled.givingUp.size} comment(s) from people still have no reply in $repo after a second session — " +
                "left for a person to answer; $told: $which ---\n",
        )
        refused.firstOrNull()?.let { (_, e) -> reportGitHubWriteFailure(task, repo, e, "tell a reviewer that a person has to answer") }
    }

    /**
     * Re-reads every pull request this task has, right now, and persists the approvals and the card's PR Info (merged or
     * closed, conflicts, unresolved threads, build), including pull requests the monitor no longer watches (QA, merged).
     * The manual counterpart of the ten-minute job: the card shows a stored snapshot that may be merely behind.
     *
     * Reads only: no Jira transition, session or phase move, and the monitor's watch is left as it is. Returns one line
     * per failed read, as the card's alert shows it; empty when every read landed. Whatever could be read is saved
     * either way.
     *
     * Read with the portal's own token like every other read: a personal token that cannot see the repository answers
     * 404, and a raw "Not Found" for a pull request that is right there is useless. Findings go onto the task as it is
     * afterwards, only the fields in [REVIEW_MONITOR_FIELDS].
     */
    fun refreshPrStatus(taskId: UUID): List<String> {
        val task = taskRepository.findById(taskId).orElseThrow { IllegalArgumentException("No task $taskId") }
        val targets = task.repoTargets.filter { it.prUrl != null }
        if (targets.isEmpty()) return listOf("This task has no pull request yet — nothing to read.")
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val problems = mutableListOf<String>()
        val owned = REVIEW_MONITOR_FIELDS.capture(task)
        for (target in targets) {
            val prNumber = PrUrls.numberOf(target.prUrl)
            if (prNumber == null) {
                problems += "${target.repo}: ${target.prUrl} is not a pull-request URL."
                continue
            }
            try {
                val approvers = TaskGitHubIdentityService.asPortal { gitHubClient.approvalLogins(org, target.repo, prNumber) }
                target.approvalCount = approvers.size
                // Recorded with the count: the gate needs to know whether a human is among them, and the bot list can
                // change without the approvals changing.
                target.approvedBy = approvers.joinToString(", ").ifEmpty { null }
                target.lastReviewCheck = Instant.now()
            } catch (e: Exception) {
                val why = GitHubAuthTrouble.explain(e, org, target.repo, null) ?: readFailureReason(e)
                problems += "${target.repo} PR #$prNumber: could not read the approvals: $why"
                logger.warn { "Manual approval refresh failed for ${task.issueKey}/${target.repo}: ${e.message}" }
            }
            problems += readPrInfo(task, target, prNumber, org, problems).problems
        }
        if (owned.anyChangeIn(task)) taskWriter.update(taskId) { fresh -> owned.applyChanges(task, fresh) }
        return problems
    }

    /**
     * The same rule as [DeliveryTask.allPrTargetsApproved], over this run's monitored targets; keep them in step.
     *
     * Per-target rather than [ApprovalGate.approved]'s list form: the targets here are already the ACTIVE ones, and the
     * list form also answers "no pull request at all", which would change what an empty list means at this seam.
     */
    internal fun allTargetsApproved(
        targets: List<DeliveryRepoTarget>,
        threshold: Int,
        bots: Set<String>,
    ): Boolean = targets.all { ApprovalGate.approved(it.approvalCount, it.approvedBy, threshold, bots) }

    /** Only the count, to tell "not reviewed enough yet" apart from "reviewed, but by nobody human". */
    internal fun allTargetsAtThreshold(
        targets: List<DeliveryRepoTarget>,
        threshold: Int,
    ): Boolean = targets.isNotEmpty() && targets.all { it.approvalCount >= threshold }

    /**
     * If any PR-bearing (active) target still lacks its review.md, make progress on exactly one this cycle (spawn a
     * summary session, or write the deterministic fallback once attempts are exhausted) and return true so the caller
     * HOLDS the phase. False when every active target has its doc. Targets without a PR are never in [activeTargets];
     * one whose review.md an external agent handed back already has it ([DeliveryRepoTarget.reviewDocFromAgent]).
     *
     * Whatever writes the document is decided again on the task as it is first ([stillToSummarize]).
     */
    private fun ensureReviewDocsThenHold(
        task: DeliveryTask,
        activeTargets: List<DeliveryRepoTarget>,
        org: String,
        threshold: Int,
        writes: MonitorWrites,
    ): Boolean {
        val target = activeTargets.firstOrNull { !it.reviewDocGenerated && !it.reviewDocFromAgent } ?: return false
        val prNumber = PrUrls.numberOf(target.prUrl)
        if (prNumber == null) {
            // An active target with no parseable PR can't get a doc — don't wedge the phase.
            target.reviewDocGenerated = true
            return true
        }
        if (phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(task.id!!)).external) {
            // The agent's rounds write this repository's review.md; with none, the portal's summary is the deterministic
            // one, filed through the store and the API — nothing local runs for a review the agent owns.
            val body = reviewFallbackBody(task, target, prNumber, org)
            if (!stillToSummarize(task, target, writes, "the review summary")) return true
            agentDocumentWriter.writeOnPushedBranch(
                task,
                DeliveryPhase.REVIEW,
                listOf(target),
                listOf(AgentDocument(repo = target.repo, filename = "review.md", content = body)),
            )
            target.reviewDocGenerated = true
            return true
        }
        if (target.reviewDocAttempts >= REVIEW_DOC_MAX_ATTEMPTS) {
            if (!stillToSummarize(task, target, writes, "the fallback review summary")) return true
            logger.warn { "${task.issueKey}/${target.repo}: review-doc generation exhausted — writing fallback" }
            writeReviewDocFallback(task, target, prNumber, org)
            target.reviewDocGenerated = true
            return true
        }
        // No attempt spent on a session the gate would refuse: the phase holds, and a later pass writes the summary.
        if (heldBack(task, "review summary")) return true
        // Before the worktree is touched: preparing it pulls and merges under whatever session took the task meanwhile,
        // or a start being prepared.
        if (agentSessionManager.isBusy(task.id!!)) return true
        // Read once, for the exclusion here and the prompt's STEP 3: told to commit review.md, the session must find the
        // directory committable; told not to, it must find it excluded.
        val commitDocument = storageTargets.git()
        val sessionWorkingDir =
            try {
                prepareWorkspace(target.repo, target.branch)
                    .also { workspaceManager.excludeDocuments(target.repo, task.issueKey, excluded = !commitDocument) }
            } catch (e: Exception) {
                // A worktree that cannot be prepared burns an attempt instead of throwing out of the pass, so a
                // repository that stays broken ends up with the deterministic fallback rather than holding the phase
                // forever. A clone whose exclude list cannot be written goes the same way.
                target.reviewDocAttempts++
                logger.warn {
                    "${task.issueKey}/${target.repo}: cannot prepare a worktree for review.md " +
                        "(attempt ${target.reviewDocAttempts}): ${e.message}"
                }
                return true
            }
        val approvers =
            try {
                approversOf(target.repo, prNumber)
            } catch (_: Exception) {
                emptySet()
            }
        val prompt = buildReviewSummaryPrompt(task, target, prNumber, target.approvalCount, threshold, approvers, commitDocument)
        if (!stillToSummarize(task, target, writes, "a review-summary session")) return true
        val issueKey = task.issueKey
        val prUrl = target.prUrl
        val started =
            phaseExecutor.startForTask(
                ExecutionSpec(
                    kind = ExecutionKind.REVIEW_REWORK,
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    phaseKey = task.phase.name,
                    prompt = prompt,
                    workingDir = sessionWorkingDir,
                    repo = target.repo,
                    branch = target.branch,
                    // The only status the monitor starts a session from (whyLeftAlone): a lost one leaves the task there.
                    returnStatus = PhaseStatus.WAITING_APPROVAL,
                ),
            ) { taskId, _ ->
                onReviewSummaryComplete(taskId, issueKey, target.repo, target.branch, prUrl)
            }
        if (started) {
            // Count only an attempt that launched: a throttled start must not burn the budget.
            target.reviewDocAttempts++
            sessionStarted(task, writes)
            logger.info { "${task.issueKey}/${target.repo}: generating review.md (attempt ${target.reviewDocAttempts})" }
        }
        return true
    }

    /**
     * Whether [target]'s review summary is still the pass's to write, on the task as it is now: the same REVIEW, nothing
     * running on it here or at an agent, and the summary neither filed nor started meanwhile.
     */
    private fun stillToSummarize(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        writes: MonitorWrites,
        what: String,
    ): Boolean =
        writes.write { fresh ->
            stillAsDecided(task, fresh, target, writes, what) {
                when {
                    externalAgentDispatchService.hasActiveExternal(fresh.id!!) -> "an agent is working on it"
                    it.reviewDocGenerated || it.reviewDocFromAgent -> "its review summary was filed meanwhile"
                    it.reviewDocAttempts != target.reviewDocAttempts -> "another summary was started meanwhile"
                    else -> null
                }
            }
        } == true

    /**
     * On summary-session success: file review.md and mark the doc generated iff it was actually written — on the task as
     * it is once the filing is done, and only for the pull request the summary was written about.
     */
    private fun onReviewSummaryComplete(
        taskId: UUID,
        issueKey: String,
        repo: String,
        branch: String,
        prUrl: String?,
    ) {
        try {
            val workingCopy = workspaceManager.sessionDir(repo, branch)
            val docsDir = File(workingCopy, "docs/$issueKey")
            if (AgentFiles.isFile(File(docsDir, "review.md"), workingCopy)) {
                phaseDocuments.harvest(issueKey, repo, docsDir)
                taskWriter.update(taskId) { fresh ->
                    fresh.repoTargets.find { it.repo == repo && it.prUrl == prUrl }?.reviewDocGenerated = true
                }
                logger.info { "$issueKey/$repo: review.md generated" }
            } else {
                logger.warn { "$issueKey/$repo: summary session finished but review.md missing — will retry" }
            }
        } catch (e: Exception) {
            logger.warn { "Post-review-summary failed for $taskId: ${e.message}" }
        }
    }

    /**
     * Prepares the per-branch worktree for a review session on [branch] and returns the session workingDir (relative to
     * repos-base-path). The CI fix, the review sessions and [MergeConflictService] all start here.
     */
    internal fun prepareWorkspace(
        repo: String,
        branch: String,
    ): String {
        val baseBranch = BaseBranch.require(deliverySettingsResolver)
        val rel = workspaceManager.prepare(repo, branch, WorkspaceSpec.Branch(branch, baseBranch))
        val wt = File("$reposBasePath/$rel")
        try {
            runGitOnRemote(wt, "pull", "origin", branch)
        } catch (e: Exception) {
            logger.warn { "Could not pull $branch in worktree $rel: ${e.message}" }
        }
        mergeBase(wt, repo, branch, baseBranch)
        return rel
    }

    /** Merge origin/base into the branch checkout; abort cleanly on conflicts (agent handles it). */
    private fun mergeBase(
        dir: File,
        repo: String,
        branch: String,
        baseBranch: String,
    ) {
        try {
            // The merge commit's identity, author and committer both: the task owner's, as every caller runs inside
            // onBehalfOfOwner — else the server's default (PortalGit).
            runGit(dir, *TaskGitHubIdentityService.gitIdentityFlags(), "merge", "origin/$baseBranch", "--no-edit")
        } catch (e: Exception) {
            try {
                runGit(dir, "merge", "--abort")
            } catch (_: Exception) {
            }
            logger.warn { "Could not auto-merge $baseBranch into $branch in $repo: ${e.message}" }
        }
    }

    /**
     * Runs a git command that talks to the remote (fetch, pull, push) with the GitHub token in force (the owner's inside
     * [TaskGitHubIdentityService.onBehalfOfOwner], the portal's otherwise) as an HTTP Basic header, never in the remote URL, so
     * no token is written to disk.
     *
     * Separate from [runGit] on purpose: everything that needs a credential must come through here, because git reads no
     * `GITHUB_TOKEN` and a bare network command falls back to whatever the container's `HOME` holds (one shared account
     * for every task) or hangs waiting for a password. Throws on failure like [runGit].
     */
    private fun runGitOnRemote(
        dir: File,
        vararg args: String,
    ): String {
        val token = credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)
        if (token == null) logger.warn { "GITHUB_TOKEN not configured — `git ${args.first()}` will likely be refused" }
        val result = gitExecutor.run(dir, args.toList(), token)
        if (!result.ok) {
            throw RuntimeException("git ${args.joinToString(" ")} failed (exit ${result.exitCode}): ${result.output}")
        }
        return result.output
    }

    /**
     * Runs a git command that stays in [dir] (add, status, commit, merge) through [gitExecutor], under its time limit: a git
     * that hangs is stopped there and answered as a failure, instead of holding the pass for good. Throws on failure.
     */
    private fun runGit(
        dir: File,
        vararg args: String,
    ): String {
        val result = gitExecutor.run(dir, args.toList())
        if (!result.ok) {
            throw RuntimeException("git ${args.first()} failed (exit ${result.exitCode}): ${result.output}")
        }
        return result.output
    }

    /**
     * What a session is told when new review comments land. [scopeBlock] and [commentSummary] come from the caller, so
     * this stays a pure function of its inputs. The judgement rules live in
     * [PhasePromptBuilder.REVIEW_COMMENT_JUDGEMENT], appended below with the scope policy; what is left here is the
     * mechanics: where the code is, how to reply, what to report.
     */
    internal fun buildReviewResponsePrompt(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        commentSummary: String,
        scopeBlock: String,
        templates: PromptTemplates = templatesOf(task),
        roundLine: String? = null,
    ): String {
        val org = GitHubOrgName.require(deliverySettingsResolver)
        // Every reply says which of its rounds the pull request is in, when the project counts them.
        val roundRule =
            roundLine
                ?.let { "            - Put the line `$it` at the end of every reply, on a line of its own, just before the marker below.\n" }
                .orEmpty()
        val runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)
        val verify =
            if (runTests) {
                "- Run tests to verify the fix doesn't break anything\n- Run linter"
            } else {
                "- Build what you changed and run the linter — do not write or run tests; CI runs them on the pull request"
            }
        return """
            You are a Cruise Developer responding to PR review comments for ${task.issueKey}.

            IMPORTANT CONTEXT:
            - You are working in repository: ${target.repo}
            - You are on branch: ${target.branch} (already checked out and up-to-date)
            - PR number: #$prNumber
            - DO NOT switch branches. You are already on the correct branch.

            {{SCOPE}}

            NEW REVIEW COMMENTS — each labelled
            [id=<N>, kind=inline, thread=<N> | kind=review-summary, author=<login> (human|BOT), BLOCKING|ADVISORY].
            Those labels are the portal's own record of the pull request, not a guess: weigh every comment
            by the JUDGING REVIEW COMMENTS rules below BEFORE you change anything. A comment also labelled
            STILL UNANSWERED is a person's that an earlier session was given and left without a reply:
            answer it in this session.
            {{COMMENTS}}

            FOR THE COMMENTS YOU DECIDED TO FIX:
            - Fix the code — inside the task scope above, and nothing beyond it.
            {{VERIFY}}
            - Commit with message: "${task.issueKey}: address review — <brief description>"
            - Push to origin/${target.branch}

            REPLY TO EVERY COMMENT YOU JUDGED (MANDATORY):
            Whether you fixed it, declined it, or found it does not apply — the author gets an answer, and
            an answer is a complete response on its own. A HUMAN is always answered, in this session, even
            when you could not commit or push (rule 5 below).
            - For `kind=inline` comments → reply on the same thread, to its FIRST comment — the `thread` id.
              GitHub takes no reply to a reply, and a follow-up like "any feedback?" is one:
              `gh api repos/$org/${target.repo}/pulls/$prNumber/comments/<thread>/replies -f body="<your reply>"`
            - For `kind=review-summary` comments — a review's summary or a comment in the PR conversation,
              neither has a thread → post a top-level PR comment that @-mentions the author and references
              the comment:
              `gh api repos/$org/${target.repo}/issues/$prNumber/comments -f body="@<user> <your reply>"`
            - Reply body, terse, exactly one of:
              • `Fixed in <short-sha>: <one line on what changed>`
              • `Agreed, not pushed: <what you changed, and what stopped the commit or the push>`
              • `Declined: <one-line technical reason>`
              • `Out of scope of ${task.issueKey}: <one line; what belongs in a separate ticket>`
              • `Not reproducible: <what you checked, why the described case cannot occur>`
              • `Answer: <the answer>` — to a question. A follow-up in a thread ("any feedback?") gets where
                that thread's first comment stands, in whichever form above fits.
              • `Noted: <where the thread stands>` — to a person's acknowledgement.
$roundRule            - End every reply with ${PortalReplies.MARKER} — GitHub does not show it, and it is how the
              portal tells your replies from a reviewer's.
            - Only a BOT's comment that asked for nothing (rule 1 below) goes without a reply.
            - Use the GITHUB_TOKEN from the environment (already exported as GH_TOKEN). Do not prompt for credentials.

            WHEN A COMMENT TAKES THE CHANGE PAST ITS PLAN, OR PAST YOU:
            - When what you change for a comment departs from docs/${task.issueKey}/plan.md — a dependency, a component or
              a file the plan does not have — write a line in docs/${task.issueKey}/review.md (create it if there is none)
              that begins `PLAN CONFLICT:` and says what departs and why.
            - When a comment cannot be settled without a person — a decision only a person can take, access you do not
              have — write a line there that begins `NEEDS HUMAN:` and says what you need.
            Cruise then stops the task for a person; each line is read once.

            OUTPUT SUMMARY (last):
            - Fixed: id, commit ref, reply posted: yes/no.
            - Agreed, not pushed: id, what stopped it, reply posted: yes/no.
            - Declined / Not reproducible: id, what you checked, reply posted: yes/no.
            - Answered / Noted: id, reply posted: yes/no.
            - Out of scope: id, what a separate ticket would have to do, and say plainly that it needs a
              person's decision — especially where the author is BLOCKING the pull request.
            - Skipped (a BOT's comment that asked for nothing): ids only.

            IMPORTANT:
            - Do not create new PRs or branches. Only commit and push to the existing branch.
            - NO AI attribution, sign-off, or trailer lines in commits.
            """
            // Substituted AFTER trimIndent, not interpolated: comment bodies have no indentation of their own, so an
            // interpolated block would zero the smallest indent, trimIndent would remove nothing and the prompt would
            // reach the agent in a twelve-space frame.
            .trimIndent()
            .replace("{{SCOPE}}", scopeBlock)
            .replace("{{VERIFY}}", verify)
            .replace("{{COMMENTS}}", commentSummary) + PhasePromptBuilder.REVIEW_COMMENT_JUDGEMENT +
            PhasePromptBuilder.codeSessionPolicies(runTests, documentsOnBranch = storageTargets.git(), templates = templates)
    }

    /** The prompt templates [task] keeps ([PromptTemplateSource.forTask]) — the code's own in a test that gives none. */
    private fun templatesOf(task: DeliveryTask): PromptTemplates = promptTemplates?.forTask(task) ?: PromptTemplates.BUILT_IN

    /**
     * The task as a boundary: what this session may change. The summary lives on the task row, the description and
     * mapped fields only in Jira, the pull request's file list in GitHub; all three are read here and handed over as
     * text because the agent can reach none of them.
     *
     * Every read may fail without taking the session with it: a scope the portal could not assemble is said out loud
     * rather than left blank, so a session told nothing does not look like one told there is nothing (as
     * [JiraPhaseContextReader] does).
     */
    internal fun taskScopeBlock(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
    ): String {
        val lines = mutableListOf<String>()
        lines += "- Issue: ${task.issueKey} — ${task.summary?.trim()?.ifEmpty { null } ?: "(no summary recorded)"}"

        val jira =
            try {
                if (task.inJira) jiraPhaseContextReader.readForScope(task.issueKey) else jiraPhaseContextReader.ownContext(task)
            } catch (e: Exception) {
                logger.warn { "${task.issueKey}: could not read Jira for the review scope block: ${e.message}" }
                null
            }
        if (jira == null) {
            lines += "- Description: Jira could not be read at all — only the summary above is known."
        } else {
            lines += "- Description: ${clipForScope(jira.description) ?: "EMPTY in Jira — the summary above is all the ticket says."}"
            jira.customSections.forEach { section ->
                clipForScope(section.text)?.let { lines += "- ${section.label}: $it" }
            }
        }

        val files =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.listPrFiles(org, target.repo, prNumber) }
            } catch (e: Exception) {
                logger.warn { "${task.issueKey}/${target.repo}: could not list PR #$prNumber files: ${e.message}" }
                null
            }
        if (files == null) {
            lines += "- Files this pull request changes: GitHub could not be read — judge scope from the description above."
        } else {
            val shown = files.take(SCOPE_MAX_FILES)
            lines += "- Files this pull request changes (${files.size}):"
            shown.forEach { lines += "    $it" }
            if (files.size > shown.size) lines += "    … +${files.size - shown.size} more"
        }

        return (
            listOf("TASK SCOPE — the boundary for every change you make here:") + lines +
                listOf(
                    "",
                    "A comment asking for something that is neither in those files nor required by the",
                    "description above is, by default, outside the scope.",
                )
        ).joinToString("\n")
    }

    /**
     * Scope text is a boundary marker, not the briefing an implementing phase gets: the opening lines say what the task
     * is and a pasted log dump does not. Clipped far shorter than the reader's own 20k limit, and the clipping is
     * admitted in place so nothing reads as the whole field.
     */
    private fun clipForScope(text: String?): String? {
        val trimmed = text?.trim()?.ifEmpty { null } ?: return null
        if (trimmed.length <= SCOPE_MAX_TEXT_CHARS) return trimmed
        return trimmed.take(SCOPE_MAX_TEXT_CHARS) +
            "\n… [clipped: ${trimmed.length} characters in Jira, first $SCOPE_MAX_TEXT_CHARS shown]"
    }

    /**
     * One comment as the session sees it, with the two facts it cannot work out itself: whether the author is a review
     * bot, and whether that author's CHANGES_REQUESTED still stands. A bot is labelled ADVISORY even when it requested
     * changes: an invented edge case must not stop a task, and the approval gate likewise takes no bot's word for an
     * approval.
     */
    internal fun labelledComments(
        comments: List<GitHubReviewComment>,
        bots: Set<String>,
        blockers: Set<String>,
        owedIds: Set<Long> = emptySet(),
    ): String =
        comments.joinToString("\n\n") { c ->
            val isBot = bots.any { it.equals(c.user, ignoreCase = true) }
            val who = if (isBot) "${c.user} (BOT)" else "${c.user} (human)"
            val weight = if (!isBot && blockers.any { it.equals(c.user, ignoreCase = true) }) "BLOCKING" else "ADVISORY"
            // The thread is what a reply goes to: GitHub takes no reply to a reply.
            val kind = if (c.path != null) "inline, thread=${PortalReplies.threadOf(c)}" else "review-summary"
            val still = if (c.id in owedIds) ", STILL UNANSWERED" else ""
            val fileInfo = if (c.path != null) " (file: ${c.path})" else ""
            "[id=${c.id}, kind=$kind, author=$who, $weight$still]$fileInfo:\n${c.body}"
        }

    internal fun buildReviewSummaryPrompt(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        approvalCount: Int,
        approvalThreshold: Int,
        approvers: Set<String>,
        commitDocument: Boolean = storageTargets.git(),
    ): String {
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val approverList = if (approvers.isEmpty()) "(none recorded)" else approvers.sorted().joinToString(", ")
        return """
            You are a Cruise Developer finalizing the REVIEW phase for ${task.issueKey}.
            Your ONLY job now is to write a concise review-summary document. Do NOT change code.

            CONTEXT:
            - Repository: ${target.repo}
            - Branch: ${target.branch} (already checked out and up-to-date). Do NOT switch branches.
            - PR number: #$prNumber
            - Approvals: $approvalCount (threshold $approvalThreshold). Approved by: $approverList

            STEP 1 — Gather the review conversation (read-only):
            - `gh pr view $prNumber --repo $org/${target.repo} --comments`
            - `gh api repos/$org/${target.repo}/pulls/$prNumber/comments` (inline threads, including
              your own "Fixed in …" / "Declined: …" replies)
            Use GH_TOKEN from the environment. Do not prompt for credentials.

            STEP 2 — Write the file docs/${task.issueKey}/review.md with EXACTLY these sections:

            # Review Summary — ${task.issueKey} (${target.repo} PR #$prNumber)

            ## Outcome
            - Final status (e.g. "Ready to merge"; approvals $approvalCount/$approvalThreshold)
            - Approved by: $approverList
            - Changes requested then resolved by: <users, or "none">

            ## Key Feedback & Resolutions
            - <reviewer> (<file:line | general>): <summary of the ask>
              - Resolution: Fixed in <short-sha> — <what changed> | Declined — <reason>
            (If there were no review comments, write: "No review comments; approved by $approverList.")

            ## Notable Decisions
            - Declined items / disagreements with rationale (or "none").

            ## Files Touched During Review
            - Files changed by review fixes (or "none").

            ${reviewSummaryFiling(task.issueKey, target.branch, commitDocument)}
            """.trimIndent()
    }

    /**
     * What the summary session must do with review.md once it is written. Two texts because the answer differs: when the
     * branch is not a storage target, `docs/{issueKey}` is locally excluded and `git add` is refused, so the portal
     * files the document; when it is one, the document belongs on the branch a reviewer reads, and a session told not to
     * commit would lose it with the worktree.
     *
     * Continuation lines carry the prompt's own 12-space indent so the single-line interpolation survives `trimIndent()`
     * and ktlint has nothing to re-indent.
     */
    private fun reviewSummaryFiling(
        issueKey: String,
        branch: String,
        commitDocument: Boolean,
    ): String =
        if (!commitDocument) {
            """STEP 3 — Stop there. Do NOT commit, do NOT push, do NOT `git add` anything.
            The portal files the document itself; the directory is locally excluded, so `git add` is refused.

            RULES:
            - Do NOT modify code, switch branches, or open PRs.
            - Keep the summary concise and factual. Output one confirmation line at the end."""
        } else {
            """STEP 3 — Commit and push:
            - `git add docs/$issueKey/review.md`
            - `git commit -m "$issueKey: Review phase summary"`
            - `git push origin $branch`

            RULES:
            - Do NOT modify code, switch branches, or open PRs.
            - NO AI attribution, sign-off, or trailer lines in the commit.
            - Keep the summary concise and factual. Output one confirmation line at the end."""
        }

    /**
     * The deterministic review.md: who approved, and every review comment as it stands — what the portal writes when no
     * summary session ran or none could, and the whole summary of a review an external agent owns but did no round in.
     */
    internal fun reviewFallbackBody(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
    ): String {
        val comments =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviewComments(org, target.repo, prNumber) }
            } catch (_: Exception) {
                emptyList()
            }
        val approvers =
            try {
                approversOf(target.repo, prNumber)
            } catch (_: Exception) {
                emptySet()
            }
        val approverList = if (approvers.isEmpty()) "(none recorded)" else approvers.sorted().joinToString(", ")
        return buildString {
            appendLine("# Review Summary — ${task.issueKey} (${target.repo} PR #$prNumber)")
            appendLine()
            appendLine("## Outcome")
            appendLine("- Approvals: ${target.approvalCount}")
            appendLine("- Approved by: $approverList")
            appendLine()
            appendLine("## Review Comments")
            if (comments.isEmpty()) {
                appendLine("No review comments; approved by $approverList.")
            } else {
                for (c in comments) {
                    val where = if (c.path != null) " (${c.path})" else ""
                    appendLine("- **${c.user}**$where: ${c.body.replace("\n", " ").trim()}")
                }
            }
            appendLine()
            appendLine("_Generated automatically (review-summary session unavailable)._")
        }
    }

    /**
     * Deterministic fallback when the review-summary session cannot produce the doc: writes review.md from data the
     * GitHub client exposes, files it in every configured content store and, when the branch is a target too, commits
     * and pushes it best effort. Never throws: the on-disk file alone satisfies the Documents tab.
     */
    internal fun writeReviewDocFallback(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
    ) {
        // The doc must land on the task branch's worktree, prepared on demand.
        val repoDir =
            try {
                val baseBranch = BaseBranch.require(deliverySettingsResolver)
                File("$reposBasePath/${workspaceManager.prepare(target.repo, target.branch, WorkspaceSpec.Branch(target.branch, baseBranch))}")
            } catch (e: Exception) {
                logger.warn { "Cannot prepare worktree for fallback review.md (${task.issueKey}): ${e.message}" }
                return
            }
        if (!repoDir.exists()) {
            logger.warn { "Repo dir $repoDir missing — cannot write fallback review.md for ${task.issueKey}" }
            return
        }
        val body = reviewFallbackBody(task, target, prNumber, org)
        val docsDir = File(repoDir, "docs/${task.issueKey}")
        try {
            // Into the working copy, through no link a session left there (AgentFiles).
            AgentFiles.writeText(File(docsDir, "review.md"), repoDir, body)
        } catch (e: Exception) {
            logger.warn { "Fallback review.md write failed for ${task.issueKey}/${target.repo}: ${e.message}" }
            return
        }
        if (phaseDocuments.enabled()) {
            runCatching { phaseDocuments.harvest(task.issueKey, target.repo, docsDir) }
                .onFailure { logger.warn { "Fallback review.md could not be filed for ${task.issueKey}/${target.repo}: ${it.message}" } }
        }
        // Both can be true: a document filed in a store may still belong on the branch a reviewer reads.
        if (!storageTargets.git()) return
        try {
            // An exclusion left from when the branch was not a target would refuse the `git add` below.
            workspaceManager.excludeDocuments(target.repo, task.issueKey, excluded = false)
            runGit(repoDir, "add", "docs/${task.issueKey}/review.md")
            if (runGit(repoDir, "status", "--porcelain", "docs/${task.issueKey}/review.md").isNotBlank()) {
                // -c user.*, not --author: the commit carries ONE identity (author and committer), the one
                // this pass runs under — a split renders on GitHub as "X authored and Y committed".
                runGit(repoDir, *TaskGitHubIdentityService.gitIdentityFlags(), "commit", "-m", "${task.issueKey}: Review phase summary")
                // And the push carries a token explicitly, like every other push the portal makes.
                runGitOnRemote(repoDir, "push", "origin", target.branch)
            }
        } catch (e: Exception) {
            logger.warn { "Fallback review.md commit/push failed for ${task.issueKey}/${target.repo}: ${e.message}" }
        }
    }

    /**
     * A monitor-side GitHub write that the token refused lands on the card; anything else stays a warn. The phase is not
     * failed: this runs long after the phase's own work, and an unsent review request is no reason to declare the
     * implementation broken.
     */
    private fun reportGitHubWriteFailure(
        task: DeliveryTask,
        repo: String,
        error: Exception,
        what: String,
    ) {
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val explained = GitHubAuthTrouble.explain(error, org, repo, TaskGitHubIdentityService.currentTokenOwner())
        if (explained != null) {
            taskGitHubTroubleService.record(task, "Could not $what on the $repo pull request. $explained", failPhase = false)
            // Onto the task as it is now: [task] may be a copy loaded before the GitHub calls that failed.
            taskWriter.update(task.id!!) { fresh ->
                fresh.githubTokenError = task.githubTokenError
                fresh.githubTokenErrorAt = task.githubTokenErrorAt
            }
        } else {
            logger.warn { "Failed to $what for ${task.issueKey}/$repo: ${error.message}" }
        }
    }

    /**
     * The external counterpart of the local rework callback: the agent already pushed its fixes, so record the comments
     * as handled and re-request the commenting reviewers. Records on the caller's [task] and leaves writing it to the
     * caller: saving a copy of its own would be overwritten by the result path's copy, still carrying the old comment
     * count, and the next pass would hand the same comments out again.
     *
     * [handledIds] are the comments the round was queued with, and [handledCount] how many there were; a round queued
     * before ids were kept has only the count ([HandledReviewComments.roundAnswered]).
     */
    fun completeExternalRework(
        task: DeliveryTask,
        repo: String,
        handledCount: Int,
        handledIds: List<Long>?,
    ) {
        val target = task.repoTargets.find { it.repo == repo } ?: return
        val prNumber = target.prUrl?.substringAfterLast('/')?.toIntOrNull() ?: return
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val comments =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviewComments(org, repo, prNumber) }
            } catch (e: Exception) {
                logger.warn { "external: could not read commenters for ${task.issueKey}/$repo: ${e.message}" }
                null
            }
        val commenters = HandledReviewComments.roundAnswered(target, handledCount, handledIds, comments).map { it.user }
        rerequestAfterRework(task, repo, prNumber, org, commenters)
    }

    /**
     * After an agent started a repository over on the same pull request: every comment already on it is about discarded
     * code, and none may come back as a round of fixes. A read failure leaves the watermark as it was; at worst those
     * comments are handed out once.
     */
    fun markAllCommentsHandled(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        val prNumber = PrUrls.numberOf(target.prUrl) ?: return
        val org = GitHubOrgName.require(deliverySettingsResolver)
        // Answers owed on the code that was thrown away are owed no more.
        target.reviewOwedCommentIds = null
        try {
            HandledReviewComments.allHandled(
                target,
                TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviewComments(org, target.repo, prNumber) },
            )
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}/${target.repo}: could not count the comments of PR #$prNumber after a start-over: ${e.message}" }
        }
    }

    /**
     * Re-requests review from [commenters] minus those whose latest review is already APPROVED. Honors
     * AUTO_REREQUEST_REVIEWERS_ENABLED. A review request shows on the pull request as coming from somebody, so it runs
     * as the owner (callbacks and API threads have no ambient override, hence the explicit wrap). Shared by the local
     * rework callback and the external result path.
     */
    private fun rerequestAfterRework(
        task: DeliveryTask,
        repo: String,
        prNumber: Int,
        org: String,
        commenters: List<String>,
    ) {
        val currentApprovers =
            try {
                approversOf(repo, prNumber)
            } catch (e: Exception) {
                logger.warn { "Failed to fetch approvers for ${task.issueKey}/$repo: ${e.message}" }
                emptySet()
            }
        // Review bots are never asked to look again: a bot that commented without approving satisfies neither filter
        // above, and a fresh review request produces fresh comments, which spawn the next session, which re-requests it
        // again.
        val bots = deliverySettingsResolver.botLogins()
        val reviewers =
            commenters
                .distinct()
                .filterNot { it in currentApprovers }
                .filterNot { login -> bots.any { it.equals(login, ignoreCase = true) } }
        val autoRerequest =
            deliverySettingsResolver.getBoolean(
                DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED,
                true,
            )
        if (!autoRerequest) {
            logger.debug { "Auto-re-request disabled — skipping reviewer re-request for ${task.issueKey}/$repo" }
        } else if (reviewers.isEmpty()) {
            logger.info { "Skipping re-request for ${task.issueKey}/$repo — all commenters already approved" }
        } else {
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                try {
                    gitHubClient.requestReviewers(org, repo, prNumber, reviewers)
                    logger.info {
                        "Re-requested review from $reviewers for ${task.issueKey}/$repo (skipped approvers: ${currentApprovers - reviewers.toSet()})"
                    }
                } catch (e: Exception) {
                    reportGitHubWriteFailure(task, repo, e, "re-request review")
                }
            }
        }
    }

    /** GitHub usernames whose latest review on this PR is APPROVED. */
    private fun approversOf(
        repo: String,
        prNumber: Int,
    ): Set<String> {
        val org = GitHubOrgName.require(deliverySettingsResolver)
        return TaskGitHubIdentityService.asPortal { gitHubClient.approvalLogins(org, repo, prNumber) }.toSet()
    }
}
