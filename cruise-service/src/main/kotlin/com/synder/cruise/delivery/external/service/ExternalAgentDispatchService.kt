package com.synder.cruise.delivery.external.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.external.ReworkModes
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.PhaseGuidance
import com.synder.cruise.delivery.service.PhaseTimeline
import com.synder.cruise.delivery.service.RepoTargetTeardownService
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/** The worker id every externally dispatched execution carries. */
const val EXTERNAL_WORKER_ID = "external"

/** Expired leases in a row after which a run is not queued again, while a project sets none. */
private const val DEFAULT_LEASE_EXPIRY_LIMIT = 3

/** The error a run abandoned for its lease is left with. */
private const val LEASE_EXPIRED = "lease expired without a result"

/**
 * Owns the external side of dispatch: every way a phase or a round of review fixes reaches an agent's queue — a first
 * start, Request Changes, a Full rework's relaunch, a retry, the review monitor — the one git step that takes (making
 * sure IMPLEMENT's branch is on origin, through the GitHub API and never through the portal's own working copy, which
 * an agent's pushes leave behind), abandoning what an operator replaced, and requeueing expired leases.
 *
 * Nothing here runs unless the phase was sent outside — per task on the card, or by the family's global switch
 * (delivery.implement-executor, delivery.analyst-executor), both "local" by default.
 *
 * The task a dispatch is handed is read, never saved: what dispatch decides about it — the phase's clock, the branches it
 * made — is written through [DeliveryTaskWriter] onto the task as it is now.
 */
@Service
class ExternalAgentDispatchService(
    private val executionRepository: PhaseExecutionRepository,
    private val settings: DeliverySettingsResolver,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val phaseTimeline: PhaseTimeline,
    private val gitHubClient: GitHubClient,
    private val documentReader: PhaseDocumentReader,
    private val documentStore: PhaseDocumentStore,
    private val storageTargets: DocumentStorageTargets,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val mapper: ObjectMapper,
    private val repoTargetTeardownService: RepoTargetTeardownService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    /** Whether the task's phases read the snapshot of its sources; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /**
     * The task's settings snapshot each queued run is stamped with — version 1 written first for a task already under way;
     * null only in tests that build this by hand.
     */
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService? = null,
) {
    /** What a phase dispatch carries besides the task. */
    data class PhaseRequest(
        /** The operator's change request, or a brief the phase start was handed; null for a plain start. */
        val guidance: PhaseGuidance?,
        /** The portal user who asked. */
        val author: String?,
        /** This is the relaunch a Full rework makes of the phase it restarts from. */
        val fullReworkRelaunch: Boolean,
        /** Who the phase is assigned to — what a rework not pinned to the previous agent goes by. */
        val assignment: ExecutorChoice,
    )

    /** Everything a queued run is handed besides its task: what it is asked, and who may take it. */
    private data class Order(
        val mode: ExecutionMode,
        val feedback: AgentFeedback?,
        /** What the run keeps besides [feedback] ([PhaseExecution.payloadGuidance]): a brief, or a comments round's watermark. */
        val kept: String?,
        val requiredAgent: String?,
    )

    fun hasActiveExternal(taskId: UUID): Boolean = open(taskId).isNotEmpty()

    /**
     * Is anything external open on [repo] of this task: a phase run — which works on every repository of its order — or
     * a round of review fixes on this one. Every round the monitor would queue asks first: two runs on one branch at
     * once would push over each other.
     */
    fun hasOpenWorkOn(
        taskId: UUID,
        repo: String,
    ): Boolean = open(taskId).any { it.kind == ExecutionKind.PHASE || (it.kind == ExecutionKind.REVIEW_REWORK && it.repo == repo) }

    /**
     * Hands [task]'s current phase to an external agent: the one way RESEARCH…IMPLEMENT reach an agent's queue. The mode
     * comes from [ReworkModes], the request becomes the run's `feedback`, and the agent that owns the previous attempt
     * keeps a rework of it ([PhaseExecutorPolicyService.reworkAgent]).
     *
     * Abandons the task's active external runs first, always: a request that replaces the work in flight must not share
     * the branch with it, and a result from the replaced run must find its token gone (409).
     */
    fun requeuePhase(
        task: DeliveryTask,
        primaryRepo: String,
        request: PhaseRequest,
    ): PhaseExecution {
        abandonActive(task.id!!, "superseded by a fresh dispatch")
        val phase = task.phase
        val implement = phase == DeliveryPhase.IMPLEMENT
        val targets = task.scopedTargets(primaryRepo)
        val kind = request.guidance?.kind
        val mode = if (implement) ReworkModes.forImplement(targets, kind) else ReworkModes.forAnalysis(request.fullReworkRelaunch, kind)
        val text = request.guidance?.text
        val feedback =
            if (mode == ExecutionMode.INITIAL) {
                null
            } else {
                val source = ReworkModes.sourceOf(kind)
                AgentFeedback(
                    source = source,
                    text = text,
                    // A start-over IMPLEMENT reaches after re-running the analysis carries nobody's words of its own.
                    author = request.author.takeIf { source == FeedbackSource.OPERATOR && (text != null || request.fullReworkRelaunch) },
                    requestedAt = Instant.now(),
                    repos = task.reworkReposList(),
                    previous = ReworkModes.previousRequests(task, text),
                )
            }
        // No phase goes out without the branch it starts from.
        BaseBranch.require(settings)
        val order =
            Order(
                mode = mode,
                feedback = feedback,
                // A first start's text is its brief; a rework's is in its feedback.
                kept = text.takeIf { mode == ExecutionMode.INITIAL },
                requiredAgent = phaseExecutorPolicyService.reworkAgent(phase, mode, request.assignment, lastClaimerOf(task.id!!, phase.name)),
            )
        return dispatch(task, primaryRepo, order)
    }

    /**
     * Retry & continue for an external phase: the previous work order again — its mode, its request, its brief — as a
     * fresh attempt. A phase that never went out is dispatched as a first start.
     */
    fun retryPhase(
        task: DeliveryTask,
        primaryRepo: String,
        assignment: ExecutorChoice,
    ): PhaseExecution {
        val last =
            executionRepository
                .findByTaskIdAndWorkerIdOrderByCreatedAtDesc(task.id!!, EXTERNAL_WORKER_ID)
                .firstOrNull { it.kind == ExecutionKind.PHASE && it.phaseKey == task.phase.name }
                ?: return requeuePhase(task, primaryRepo, PhaseRequest(null, null, fullReworkRelaunch = false, assignment = assignment))
        abandonActive(task.id!!, "superseded by a fresh dispatch")
        val order =
            Order(
                mode = last.mode,
                feedback = ReworkModes.decode(mapper, last.payloadFeedback),
                kept = last.payloadGuidance,
                requiredAgent = phaseExecutorPolicyService.reworkAgent(task.phase, last.mode, assignment, lastClaimerOf(task.id!!, task.phase.name)),
            )
        return dispatch(task, primaryRepo, order)
    }

    private fun dispatch(
        task: DeliveryTask,
        primaryRepo: String,
        order: Order,
    ): PhaseExecution {
        // Checked first, before anything is asked for, claimed or queued: an external run with no GitHub organization set
        // would otherwise start, sit PENDING, and 409 on every claim forever — a start refusal belongs here, not in the
        // agent's log.
        GitHubOrgName.require(settings)
        // A task whose phases read the snapshot of its sources and has none finished gets one asked for — before the run
        // is queued, so an agent polling in between is not offered it with nothing collected yet.
        val asked = snapshotReadingService?.askFor(task)
        val execution =
            if (task.phase == DeliveryPhase.IMPLEMENT) {
                dispatchImplement(task, primaryRepo, order)
            } else {
                dispatchAnalyst(task, primaryRepo, order)
            }
        if (asked != null) {
            val wait = snapshotReadingService!!.waitSeconds()
            taskLog.append(
                task,
                "--- sources: snapshot ${asked.number} of ${task.issueKey} is being collected — " +
                    (if (wait > 0) "agents are offered the run once it is, $wait s at most" else "the run does not wait for it") + " ---\n",
            )
        }
        return execution
    }

    /**
     * IMPLEMENT's handoff: every scoped branch made sure of on origin and ONE pending run carrying all of them. The
     * primary repo names the row; the claim payload enumerates every target.
     */
    private fun dispatchImplement(
        task: DeliveryTask,
        primaryRepo: String,
        order: Order,
    ): PhaseExecution =
        // Wrapped HERE rather than at the callers: creating a branch is GitHub work that carries a name, and this is
        // reached from Start, Request Changes, Retry & continue, the idle watchdog, the startup reconciler and the
        // autopilot — three of which are scheduler threads with no ambient identity.
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            val targets = task.scopedTargets(primaryRepo)
            val handed = targets.map { handOff(task, it) }
            // Said on the task, not just done: the agent works from origin, so "is the branch there?" is the first
            // question when it reports it cannot find one.
            taskLog.append(task, "\n--- handed to an external agent${modeNote(order.mode)}: ${handed.joinToString(", ")} ---\n")
            logger.info { "external: ${task.issueKey} IMPLEMENT (${order.mode}) handed over — ${handed.joinToString(", ")}" }
            // The phase's clock starts here, where the phase itself does — just before the card turns it RUNNING. The wait
            // for an agent to claim the work is part of the phase, and a handoff nobody ever claims shows up as a number
            // that keeps growing.
            startClock(task)
            queue(task, targets.first().repo, targets.first().branch, ExecutionKind.PHASE, order)
        }

    /**
     * Makes sure the agent finds [target]'s branch on origin — the only git work the portal does for an external
     * IMPLEMENT, and done through the API. A branch already there (a rework, a retry, a start-over) is left exactly as it
     * is: whatever it carries is the agent's. A missing one is created from base in one commit that carries the earlier
     * phases' documents when the branch is a storage target. Its message asks no CI to skip: a squash merge copies every
     * commit's message into the base branch's commit, where a skip marker would skip that branch's CI and deploy.
     */
    private fun handOff(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): String {
        val org = GitHubOrgName.require(settings)
        val earlier =
            documentReader.read(
                task.issueKey,
                target.repo,
                target.branch,
                PhaseDocuments.before(DeliveryPhase.IMPLEMENT, task.phasesList()),
            )
        keepOwnCopies(task, target.repo, earlier)
        // The branch lives on origin from here on, and the agent moves it. The portal's own copy of it — a local phase's
        // worktree and branch, whose documents were just kept — is dropped, so a local phase that ever comes back to this
        // branch starts from what origin has, not from a copy the agent's pushes have left behind and diverged from.
        repoTargetTeardownService
            .teardown(target.repo, target.branch, prUrl = null, deleteRemoteBranch = false)
            .takeIf { it.isNotEmpty() }
            ?.let { logger.warn { "external: ${task.issueKey}/${target.repo}: the portal's own copy of the branch was not fully dropped: $it" } }
        if (TaskGitHubIdentityService.asPortal { gitHubClient.branchExists(org, target.repo, target.branch) }) {
            return "${target.repo}@${target.branch} (on origin already)"
        }
        val files = if (storageTargets.git()) earlier.mapKeys { (name, _) -> "docs/${task.issueKey}/$name" } else emptyMap()
        gitHubClient.createBranchWithFiles(
            org,
            target.repo,
            target.branch,
            BaseBranch.require(settings),
            files,
            "${task.issueKey}: phase documents for the external agent",
        )
        // Written at once: the branch is on origin from here on, whatever becomes of the rest of the handoff, and deleting
        // the task or the repository goes by this to delete it there too.
        taskWriter.update(task.id!!) { fresh -> fresh.repoTargets.find { it.repo == target.repo }?.branchCreated = true }
        val carried = if (files.isEmpty()) "" else " with ${earlier.keys.joinToString(", ")}"
        return "${target.repo}@${target.branch} (created$carried)"
    }

    /**
     * Copies the earlier phases' documents into the store — the portal's own copy when no store is selected — where they
     * are not yet. A local phase left them only in its working copy, and after a start-over the agent's reset takes them
     * off the branch: the portal puts them back from here.
     */
    private fun keepOwnCopies(
        task: DeliveryTask,
        repo: String,
        documents: Map<String, String>,
    ) {
        if (documents.isEmpty()) return
        val stored = runCatching { documentStore.list(task.issueKey, repo).toSet() }.getOrDefault(emptySet())
        documents.filterKeys { it !in stored }.forEach { (name, content) ->
            try {
                documentStore.saveOwnCopy(task.issueKey, repo, name, content)
            } catch (e: Exception) {
                logger.warn { "external: could not keep ${task.issueKey}/$repo/$name before the handoff: ${e.message}" }
            }
        }
    }

    /**
     * Queues one analysis phase — RESEARCH, DESIGN or PLAN — for an external analyst agent.
     *
     * **Nothing is pushed, and no branch is made.** An analysis phase produces a document and no code: the agent reads
     * the repositories from GitHub with its own credentials, and the document comes back through the result endpoint for
     * the portal to keep. At RESEARCH the task's branch does not exist anywhere yet; IMPLEMENT's handoff creates it, with
     * these documents on it.
     *
     * One execution covers every scoped repository, like the IMPLEMENT dispatch: the analysis is one piece of thinking
     * about one ticket, however many repositories it touches.
     */
    private fun dispatchAnalyst(
        task: DeliveryTask,
        primaryRepo: String,
        order: Order,
    ): PhaseExecution {
        val targets = task.scopedTargets(primaryRepo)
        if (targets.isEmpty()) throw IllegalStateException("${task.issueKey} has no repositories in scope — nothing to analyse")
        taskLog.append(
            task,
            "\n--- handed to an external analyst agent${modeNote(order.mode)}: ${task.phase} over " +
                "${targets.joinToString(", ") { it.repo }} — the document comes back through the API ---\n",
        )
        logger.info { "external: ${task.issueKey} queued ${task.phase} (${order.mode}) for an analyst agent" }
        // Same clock as every other phase, started where the phase starts: the wait for an agent to claim it is part of
        // the phase, and a handoff nobody claims shows up as a number that keeps growing.
        startClock(task)
        return queue(task, targets.first().repo, targets.first().branch, ExecutionKind.PHASE, order)
    }

    /**
     * A round of review fixes for the agent that owns [repo]'s pull request — from its comments, from the operator's
     * Request Changes, or from a red build; [feedback] says which. Restarts the Review clock, exactly as a local round's
     * own start does: the card then shows how long this round has been outstanding. A round of pull-request comments
     * passes [totalComments], how many comments the pull request has now: its result moves the watermark there.
     */
    fun dispatchReviewRound(
        task: DeliveryTask,
        repo: String,
        branch: String,
        feedback: AgentFeedback,
        requiredAgent: String?,
        totalComments: Int? = null,
    ): PhaseExecution = queueRound(task, repo, branch, feedback, totalComments?.let { ReworkModes.watermark(mapper, it) }, requiredAgent)

    private fun queueRound(
        task: DeliveryTask,
        repo: String,
        branch: String,
        feedback: AgentFeedback,
        kept: String?,
        requiredAgent: String?,
    ): PhaseExecution {
        startClock(task)
        return queue(task, repo, branch, ExecutionKind.REVIEW_REWORK, Order(ExecutionMode.REQUEST_CHANGES, feedback, kept, requiredAgent))
    }

    /**
     * Starts the clock of [task]'s phase on the task as it is now. A stamp left on the copy a dispatch is handed is lost —
     * nobody saves that copy — and the card then showed no time under an agent's phase, while the phase strip, which
     * reads "has it begun?" off the clock, took a finished IMPLEMENT for one that never began and let it be struck off.
     * Called inside a write the caller already holds — the review monitor's — this joins it, on that very task. A task
     * that has moved to another phase meanwhile gets no clock for the one it left.
     */
    private fun startClock(task: DeliveryTask) {
        taskWriter.update(task.id!!) { fresh -> if (fresh.phase == task.phase) phaseTimeline.stampStarted(fresh) }
    }

    /**
     * A QA hand-over for an agent: the work order asks for what goes into Notes for QA and Migration config, read from the
     * ticket and the final pull requests ([com.synder.cruise.delivery.service.JiraHandoverService]). [requiredAgent]
     * null lets any agent serving REVIEW take it.
     */
    fun dispatchHandover(
        task: DeliveryTask,
        requiredAgent: String?,
    ): PhaseExecution {
        val primary = task.targetsSorted(PrimaryRepo.orderOf(settings)).first()
        return queue(task, primary.repo, primary.branch, ExecutionKind.QA_HANDOVER, Order(ExecutionMode.INITIAL, null, null, requiredAgent))
    }

    /**
     * Request Changes on the REVIEW of a task an external agent implemented: one round per repository of the request's
     * scope that has a pull request, skipping any that already has work open. Returns what was queued — possibly nothing.
     */
    fun queueOperatorRounds(
        task: DeliveryTask,
        primaryRepo: String,
        guidance: PhaseGuidance,
        author: String?,
        requiredAgent: String?,
    ): List<PhaseExecution> {
        val source = ReworkModes.sourceOf(guidance.kind)
        return task
            .scopedTargets(primaryRepo)
            .filter { it.prUrl != null && !hasOpenWorkOn(task.id!!, it.repo) }
            .map { target ->
                dispatchReviewRound(
                    task,
                    target.repo,
                    target.branch,
                    feedback =
                        AgentFeedback(
                            source = source,
                            text = guidance.text,
                            author = author.takeIf { source == FeedbackSource.OPERATOR },
                            requestedAt = Instant.now(),
                            repos = task.reworkReposList(),
                            previous = ReworkModes.previousRequests(task, guidance.text),
                        ),
                    requiredAgent = requiredAgent,
                )
            }
    }

    /**
     * Retry & continue on an agent-run REVIEW: every repository whose latest round failed or was abandoned gets that round
     * again, unchanged, as a fresh attempt.
     */
    fun retryFailedRounds(task: DeliveryTask): List<PhaseExecution> =
        executionRepository
            .findByTaskIdAndWorkerIdOrderByCreatedAtDesc(task.id!!, EXTERNAL_WORKER_ID)
            .filter { it.kind == ExecutionKind.REVIEW_REWORK && it.repo != null }
            .groupBy { it.repo!! }
            .mapNotNull { (repo, rounds) ->
                val latest = rounds.first()
                val retryable = latest.state == ExecutionState.FAILED || latest.state == ExecutionState.ABANDONED
                if (!retryable || hasOpenWorkOn(task.id!!, repo)) return@mapNotNull null
                queueRound(
                    task,
                    repo,
                    latest.branch ?: task.repoTargets.first { it.repo == repo }.branch,
                    ReworkModes.decode(mapper, latest.payloadFeedback) ?: AgentFeedback(source = FeedbackSource.PR_COMMENTS),
                    latest.payloadGuidance,
                    latest.requiredAgent,
                )
            }

    private fun queue(
        task: DeliveryTask,
        repo: String,
        branch: String,
        kind: ExecutionKind,
        order: Order,
    ): PhaseExecution {
        val attempt = executionRepository.countByTaskIdAndKindAndPhaseKeyAndRepo(task.id!!, kind, task.phase.name, repo) + 1
        // Never fails the dispatch: a snapshot that could not be written leaves the run without a version.
        val settingsVersion = taskSettingsSnapshotsService?.ensure(task, author = null)
        return executionRepository.save(
            PhaseExecution(
                taskId = task.id!!,
                kind = kind,
                issueKey = task.issueKey,
                repo = repo,
                branch = branch,
                phaseKey = task.phase.name,
                attempt = attempt.toInt(),
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.PENDING,
                payloadGuidance = order.kept,
                requiredAgent = order.requiredAgent,
                mode = order.mode,
                payloadFeedback = ReworkModes.encode(mapper, order.feedback),
                settingsVersion = settingsVersion,
            ),
        )
    }

    /** The agent that claimed the latest external run of [phaseKey], or null when none was ever claimed. */
    fun lastClaimerOf(
        taskId: UUID,
        phaseKey: String,
    ): String? =
        executionRepository
            .findByTaskIdAndWorkerIdOrderByCreatedAtDesc(taskId, EXTERNAL_WORKER_ID)
            .firstOrNull { it.kind == ExecutionKind.PHASE && it.phaseKey == phaseKey && it.claimedBy != null }
            ?.claimedBy

    /**
     * The agent that actually ran this task's IMPLEMENT outside, or null if none ever did. Read from the run records
     * rather than from the assignment, because an assignment of plain "external" names nobody — only the claim says
     * which machine ended up with the branch.
     */
    fun lastExternalImplementer(taskId: UUID): String? = lastClaimerOf(taskId, DeliveryPhase.IMPLEMENT.name)

    /**
     * Whether the task's latest IMPLEMENT run — local or external — went to an agent. The agent then owns the branch and
     * the pull request, and a Full rework leaves both to it.
     */
    fun lastImplementWasExternal(taskId: UUID): Boolean = lastRunWasExternal(taskId, DeliveryPhase.IMPLEMENT)

    /**
     * Whether the task's latest run of [phase] — local runs are recorded too — went to an agent, which then runs the phase
     * whole: one run for every repository of its work order, where a local phase runs a session per repository. False for
     * a phase that never ran.
     */
    fun lastRunWasExternal(
        taskId: UUID,
        phase: DeliveryPhase,
    ): Boolean =
        executionRepository
            .findFirstByTaskIdAndKindAndPhaseKeyOrderByCreatedAtDesc(taskId, ExecutionKind.PHASE, phase.name)
            ?.workerId == EXTERNAL_WORKER_ID

    /** The head commit the latest CI round on [repo] was asked about, or null when there was none. */
    fun lastCiRoundHeadSha(
        taskId: UUID,
        repo: String,
    ): String? =
        executionRepository
            .findByTaskIdAndWorkerIdOrderByCreatedAtDesc(taskId, EXTERNAL_WORKER_ID)
            .asSequence()
            .filter { it.kind == ExecutionKind.REVIEW_REWORK && it.repo == repo }
            .mapNotNull { ReworkModes.decode(mapper, it.payloadFeedback) }
            .firstOrNull { it.source == FeedbackSource.CI }
            ?.ciHeadSha

    /** A run's request source, for the card; null for a run that carries none. */
    fun feedbackSourceOf(execution: PhaseExecution): FeedbackSource? = ReworkModes.decode(mapper, execution.payloadFeedback)?.source

    /** Operator intervened (stop / request changes / full rework / delete): nothing external may land late. */
    fun abandonActive(
        taskId: UUID,
        reason: String,
    ) {
        val active = open(taskId)
        if (active.isEmpty()) return
        val now = Instant.now()
        active.forEach {
            it.state = ExecutionState.ABANDONED
            it.error = reason
            it.claimToken = null
            it.finishedAt = now
        }
        executionRepository.saveAll(active)
        logger.info { "external: abandoned ${active.size} execution(s) for task $taskId — $reason" }
    }

    /**
     * The lease IS the watchdog: an expired claim is requeued as a fresh PENDING attempt — the same work order, pinned to
     * the same agent when it was pinned — until its lease has lapsed the project's limit of times in a row
     * ([DeliverySettingKeys.EXTERNAL_LEASE_EXPIRY_LIMIT]): then it is not queued again, and its phase is stopped
     * ([stopAfterExpiries]).
     *
     * A run is abandoned only while it is still claimed with its lease run out ([abandonExpired]): a heartbeat, a result
     * or a Stop that reached it after the sweep read it stands, and such a run is neither queued again nor counted.
     */
    fun sweepExpiredLeases() {
        // A QA hand-over whose lease lapsed is not queued again: the hand-over gives it to a local session
        // (JiraHandoverService.sweepAgentHandovers) — the task waits in its phase meanwhile.
        val expired =
            executionRepository
                .findByStateAndWorkerIdAndLeaseExpiresAtBefore(ExecutionState.CLAIMED, EXTERNAL_WORKER_ID, Instant.now())
                .filter { it.kind != ExecutionKind.QA_HANDOVER }
        if (expired.isEmpty()) return
        val limit = settings.getInt(DeliverySettingKeys.EXTERNAL_LEASE_EXPIRY_LIMIT, DEFAULT_LEASE_EXPIRY_LIMIT).coerceAtLeast(1)
        var requeued = 0
        expired.forEach { dead ->
            if (!abandonExpired(dead)) return@forEach
            val expiries = dead.leaseExpiries + 1
            if (expiries >= limit) {
                stopAfterExpiries(dead, expiries)
                return@forEach
            }
            executionRepository.save(
                PhaseExecution(
                    taskId = dead.taskId,
                    bugFixId = dead.bugFixId,
                    kind = dead.kind,
                    issueKey = dead.issueKey,
                    repo = dead.repo,
                    branch = dead.branch,
                    phaseKey = dead.phaseKey,
                    attempt = dead.attempt + 1,
                    leaseExpiries = expiries,
                    workerId = EXTERNAL_WORKER_ID,
                    state = ExecutionState.PENDING,
                    payloadGuidance = dead.payloadGuidance,
                    requiredAgent = dead.requiredAgent,
                    mode = dead.mode,
                    payloadFeedback = dead.payloadFeedback,
                    // The same work order under the same snapshot version: its drift is worked out again at its claim.
                    settingsVersion = dead.settingsVersion,
                ),
            )
            requeued++
        }
        if (requeued > 0) logger.warn { "external: requeued $requeued execution(s) whose lease expired" }
    }

    /**
     * Abandons [dead], read with its lease run out, in one statement that holds only while that is still so
     * ([PhaseExecutionRepository.abandonExpiredLease]), and makes the same change on [dead]. False, with nothing written,
     * when the run was renewed, ended or taken back after it was read.
     */
    private fun abandonExpired(dead: PhaseExecution): Boolean {
        val id = dead.id ?: return false
        val now = Instant.now()
        if (executionRepository.abandonExpiredLease(id, LEASE_EXPIRED, now) == 0) {
            logger.info {
                "external: ${dead.issueKey} ${dead.phaseKey} run $id was renewed, ended or taken back after its lease ran out — left as it is"
            }
            return false
        }
        dead.state = ExecutionState.ABANDONED
        dead.error = LEASE_EXPIRED
        dead.claimToken = null
        dead.finishedAt = now
        return true
    }

    /**
     * [dead]'s lease lapsed [expiries] times in a row: it is not queued again, and its phase, still running on it, is stopped
     * with the reason in the log, so a person checks the agent, then retries the phase or runs it locally. A phase that moved
     * on, or no longer runs, is left as it is.
     */
    private fun stopAfterExpiries(
        dead: PhaseExecution,
        expiries: Int,
    ) {
        logger.warn { "external: ${dead.issueKey} ${dead.phaseKey} is not queued again: its lease lapsed $expiries times in a row" }
        val taskId = dead.taskId ?: return
        val stopped =
            taskWriter.update(taskId) { fresh ->
                val running = fresh.phase.name == dead.phaseKey && fresh.phaseStatus == PhaseStatus.RUNNING
                if (running) {
                    fresh.phaseStatus = PhaseStatus.FAILED
                    phaseTimeline.stampCompleted(fresh)
                }
                running
            } == true
        if (!stopped) return
        taskLog.append(
            taskId,
            "\n--- The external agent let its lease lapse $expiries times in a row without a result: ${dead.phaseKey} is stopped. " +
                "Check the agent, then Retry the phase or run it locally. ---\n",
        )
    }

    private fun open(taskId: UUID): List<PhaseExecution> =
        executionRepository.findByTaskIdAndWorkerIdAndStateIn(taskId, EXTERNAL_WORKER_ID, listOf(ExecutionState.PENDING, ExecutionState.CLAIMED))

    private fun modeNote(mode: ExecutionMode): String =
        when (mode) {
            ExecutionMode.INITIAL -> ""
            ExecutionMode.REQUEST_CHANGES -> " (changes requested)"
            ExecutionMode.FULL_REWORK -> " (full rework)"
        }
}
