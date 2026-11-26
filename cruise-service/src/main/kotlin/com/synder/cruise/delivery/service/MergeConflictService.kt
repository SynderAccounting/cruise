package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.ReworkModes
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.exception.NotFoundException
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The card's Merge conflicts action: brings the base branch into a task branch whose pull request conflicts with it,
 * the base winning every conflict (see [PhasePromptBuilder.buildMergeConflictsPrompt]).
 *
 * The same shape as the monitor's CI fix: a local REVIEW_REWORK session on the task branch or, when the pull request
 * belongs to an external agent, a round on that agent's queue — the portal never touches an agent's branch itself.
 * GitHub is asked again before anything starts, because the card's Conflicts can be a snapshot from hours ago.
 *
 * The merge borrows the task's status: RUNNING while it runs, then back to what it was — on every outcome of a local
 * session, whose sink ([AgentSessionManager.sideSessionSink]) leaves the status alone, and on any failure to start. An
 * agent's round ends the way every round does, in the result that sets the task waiting or failed. A merge lost to a
 * restart, or aborted for silence, gives the task back the status it borrowed too: its run record keeps it
 * ([SideSessionRecovery], used by [DeliveryStartupReconciler] and [DeliveryPhaseWatchdogService]).
 */
@Service
class MergeConflictService(
    private val taskRepository: DeliveryTaskRepository,
    private val prReviewMonitorService: PrReviewMonitorService,
    private val prStatusReader: PrStatusReader,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val agentSessionManager: AgentSessionManager,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val phaseExecutor: PhaseExecutor,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    /** Where the project keeps the task's documents: the merge's prompt says whether they belong on the branch. */
    private val storageTargets: DocumentStorageTargets,
    /** The project's prompt templates, for its rules in the merge's prompt; null only in tests that build this by hand. */
    private val promptTemplates: PromptTemplateSource? = null,
) {
    /**
     * Starts the merge for [repo]'s pull request, or says why not. Refusals are `IllegalStateException`s, which the API
     * answers 409 with this text; naming a repository the task does not have is a bad request.
     */
    fun start(
        taskId: UUID,
        repo: String,
    ): MergeConflictsOutcome {
        val task = load(taskId)
        check(task.phase != DeliveryPhase.DONE) { "${task.issueKey} is done — there is nothing to merge any more" }
        val target = requireNotNull(task.repoTargets.find { it.repo == repo }) { "$repo is not a repository of ${task.issueKey}" }
        val prNumber = checkNotNull(PrUrls.numberOf(target.prUrl)) { "$repo has no pull request to merge into" }
        checkNotBusy(task, repo)
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val baseBranch = BaseBranch.require(deliverySettingsResolver)
        // The card's Conflicts can be hours old: GitHub is asked again before a session is spent on it, and whatever it
        // says lands on the card either way.
        val pr =
            checkNotNull(prReviewMonitorService.readPr(task, target, prNumber, org)) { "Could not read $repo PR #$prNumber on GitHub — try again" }
        val status = prStatusReader.read(org, target.repo, target.branch, pr)
        // Those reads took seconds: what is saved, and launched from, is the task as it is now — a save of the copy
        // loaded before them would undo whatever landed meanwhile, a second press of this button included.
        val current =
            taskWriter.update(taskId) { fresh ->
                val freshTarget = checkNotNull(fresh.repoTargets.find { it.repo == repo }) { "$repo was taken off ${fresh.issueKey} meanwhile" }
                status.applyTo(freshTarget)
                fresh
            } ?: throw NotFoundException("Delivery task not found: $taskId")
        val currentTarget = current.repoTargets.first { it.repo == repo }
        check(status.state == PrState.OPEN) { "$repo PR #$prNumber is ${status.state?.name?.lowercase()} — there is nothing to merge into" }
        // GitHub's conflicts are with the pull request's own base: merging another branch in would not clear them.
        check(pr.baseRef == baseBranch) { "$repo PR #$prNumber is aimed at ${pr.baseRef}, not $baseBranch — merge that one by hand" }
        if (status.conflicts == false) {
            return MergeConflictsOutcome(started = false, message = "No conflicts in $repo PR #$prNumber any more — PR Info updated")
        }
        checkNotBusy(current, repo)
        return launch(current, currentTarget, prNumber, org, baseBranch)
    }

    /**
     * The session is over, either way: the task gets back the status it had before the button was pressed, and the card
     * gets fresh PR Info. Right after a push GitHub may still be working mergeability out — that shows as "—" until the
     * next monitor pass or, once QA has started and the monitor no longer watches, until a Refresh.
     */
    private fun onSessionDone(
        taskId: UUID,
        repo: String,
        org: String,
        phase: DeliveryPhase,
        previousStatus: PhaseStatus,
        success: Boolean,
    ) {
        try {
            // GitHub first, the task after: a save of a copy loaded before those reads would undo what landed meanwhile.
            val status =
                taskRepository.findById(taskId).orElse(null)?.let { task ->
                    task.repoTargets.find { it.repo == repo }?.let { target ->
                        PrUrls.numberOf(target.prUrl)?.let { prNumber ->
                            prStatusReader.read(org, target.repo, target.branch, prReviewMonitorService.readPr(task, target, prNumber, org))
                        }
                    }
                }
            val how = if (success) "the session finished" else "the session failed — see its output above"
            putBack(taskId, phase, previousStatus, "\n--- Merge conflicts in $repo: $how ---\n") { task ->
                status?.let { st -> task.repoTargets.find { it.repo == repo }?.let(st::applyTo) }
            }
        } catch (e: Exception) {
            logger.warn { "Merge-conflicts bookkeeping failed for $taskId/$repo: ${e.message}" }
        }
    }

    private fun load(taskId: UUID): DeliveryTask =
        taskRepository.findById(taskId).orElseThrow { NotFoundException("Delivery task not found: $taskId") }

    private fun checkNotBusy(
        task: DeliveryTask,
        repo: String,
    ) = check(!busy(task, repo)) { "Something is already running on ${task.issueKey} — wait for it to finish" }

    /**
     * Gives the task back the status the merge borrowed, with [line] in its log — reloaded, so that nothing written
     * while the merge ran is lost. Only what the merge set is put back: a phase that moved on meanwhile, a status
     * somebody else set, or another session — or a start being prepared — that has the task now all stand. The merge's
     * own session holds no slot by now: a side session gives its slot back before its end is handled, and one that never
     * started never kept one.
     */
    private fun putBack(
        taskId: UUID,
        phase: DeliveryPhase,
        previousStatus: PhaseStatus,
        line: String,
        alsoOnTask: (DeliveryTask) -> Unit = {},
    ) {
        taskWriter.update(taskId) { task ->
            taskLog.append(task, line)
            if (task.phase == phase && task.phaseStatus == PhaseStatus.RUNNING && !agentSessionManager.isBusy(taskId)) {
                task.phaseStatus = previousStatus
            }
            alsoOnTask(task)
        }
    }

    /**
     * Whether something has the task: a RUNNING status, a session or a start being prepared holding its slot — a start
     * takes the slot before it sets the task running — or an agent's open work on [repo].
     */
    private fun busy(
        task: DeliveryTask,
        repo: String,
    ): Boolean =
        task.phaseStatus == PhaseStatus.RUNNING ||
            agentSessionManager.isBusy(task.id!!) ||
            externalAgentDispatchService.hasOpenWorkOn(task.id!!, repo)

    private fun launch(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        org: String,
        baseBranch: String,
    ): MergeConflictsOutcome {
        val taskId = task.id!!
        // RUNNING before anything starts, so a second click — or the monitor's own CI fix — finds the task busy. The
        // activity stamp too, written with the line before the status is saved: the idle watchdog measures from it, and
        // the task's last output may be days old. Borrowed from the task as it is now, which is also what it gets back.
        val (phase, previousStatus) =
            taskWriter.update(taskId) { fresh ->
                checkNotBusy(fresh, target.repo)
                val borrowed = fresh.phase to fresh.phaseStatus
                fresh.phaseStatus = PhaseStatus.RUNNING
                taskLog.append(fresh, "\n--- Merge conflicts: merging $baseBranch into ${target.branch} (${target.repo}) ---\n", activity = true)
                borrowed
            } ?: throw NotFoundException("Delivery task not found: $taskId")
        return try {
            val executor = phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(taskId))
            if (executor.external) {
                handToAgent(task, target, baseBranch, executor.agentName)
                MergeConflictsOutcome(started = true, message = "Merge handed to the agent that owns ${target.repo} PR #$prNumber")
            } else {
                // The two reasons that leave no line in the task log are named — which limit, when no slot is free; any
                // other is in the log.
                check(startSession(task, target, org, baseBranch, phase, previousStatus)) {
                    val why =
                        agentSessionManager.slotRefusal()?.let { "no free session slot: ${it.reason}" }
                            ?: "no free session slot, or a session is already running for ${task.issueKey}"
                    "The merge session for ${target.repo} could not start — $why (anything else is in the task log); try again later"
                }
                MergeConflictsOutcome(started = true, message = "Merge session started for ${target.repo} PR #$prNumber")
            }
        } catch (e: Exception) {
            // Whatever stopped it, the task must not stay RUNNING with nothing running: the idle watchdog would take that
            // for a hung phase and run the phase again.
            putBack(taskId, phase, previousStatus, "\n--- Merge conflicts in ${target.repo}: did not start — ${e.message} ---\n")
            throw e as? IllegalStateException ?: IllegalStateException("The merge for ${target.repo} could not start: ${e.message}", e)
        }
    }

    private fun startSession(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        org: String,
        baseBranch: String,
        phase: DeliveryPhase,
        previousStatus: PhaseStatus,
    ): Boolean =
        // The branch is pulled and pushed as the task's owner, like every other session on a task branch.
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            // A merge the launch gate would refuse — the project's Claude subscription paused, say — is a 409 with its reason.
            agentSessionManager.checkLaunch(task.id!!, task.phase.name)
            // The last moment to notice a session — or a start being prepared — that took the task since the checks:
            // preparing the workspace pulls and merges in it, which would pull the rug from under either.
            check(!agentSessionManager.isBusy(task.id!!)) { "Something is already running on ${task.issueKey} — wait for it to finish" }
            val workingDir = prReviewMonitorService.prepareWorkspace(target.repo, target.branch)
            val runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)
            val templates = promptTemplates?.forTask(task) ?: PromptTemplates.BUILT_IN
            phaseExecutor.startWithSink(
                ExecutionSpec(
                    kind = ExecutionKind.REVIEW_REWORK,
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    phaseKey = task.phase.name,
                    prompt =
                        PhasePromptBuilder.buildMergeConflictsPrompt(
                            task.issueKey,
                            target.repo,
                            target.branch,
                            baseBranch,
                            runTests,
                            templates,
                            documentsOnBranch = storageTargets.git(),
                        ),
                    workingDir = workingDir,
                    repo = target.repo,
                    branch = target.branch,
                    // A lost merge gives back what it borrowed, as its own end does (putBack).
                    returnStatus = previousStatus,
                    promptTemplates = templates.uses(listOf(PromptKey.PROJECT_RULES)),
                ),
                sink = agentSessionManager.sideSessionSink(task.id!!, workingDir),
                cleanup = null,
                onDone = { taskId, success -> onSessionDone(taskId, target.repo, org, phase, previousStatus, success) },
            )
        }

    private fun handToAgent(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        baseBranch: String,
        agentName: String?,
    ) {
        val text = agentInstructions(target.branch, baseBranch)
        val author = SecurityContextHolder.getContext().authentication?.name
        externalAgentDispatchService.dispatchReviewRound(
            task,
            target.repo,
            target.branch,
            feedback =
                AgentFeedback(
                    source = FeedbackSource.OPERATOR,
                    text = text,
                    author = author,
                    requestedAt = Instant.now(),
                    repos = listOf(target.repo),
                    previous = ReworkModes.previousRequests(task, null),
                ),
            requiredAgent = agentName,
        )
    }

    companion object {
        /**
         * An external agent's round: the local session's rules, as the text an OPERATOR round carries. No document — a
         * merge adds nothing to the review summary, and a round without one leaves review.md as it was.
         */
        internal fun agentInstructions(
            branch: String,
            baseBranch: String,
        ): String =
            "Merge conflicts: $branch conflicts with $baseBranch. Bring $branch up to date (git pull --no-rebase), look at " +
                "what the task changed (git diff origin/$baseBranch...HEAD), then merge origin/$baseBranch into $branch — " +
                "a merge only, never a rebase or a force-push. Resolve every conflict with $baseBranch as the source of " +
                "truth: keep everything $baseBranch changed, re-apply this task's change on top wherever it fits without " +
                "undoing what $baseBranch changed, and where the two cannot be combined keep $baseBranch's version. Build " +
                "and lint, conclude the merge with git commit --no-edit and push it to the same pull request; if the push " +
                "is rejected, pull with --no-rebase and push again, never force. Send no document for this round; say in " +
                "the result's summary which files you resolved and what of the task you dropped, and why."
    }
}
