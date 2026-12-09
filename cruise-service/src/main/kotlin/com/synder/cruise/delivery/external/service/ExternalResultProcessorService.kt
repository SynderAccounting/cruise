package com.synder.cruise.delivery.external.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.ResearchConflicts
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.RecommendedReviewers
import com.synder.cruise.delivery.domain.isAnalysisPhase
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.dto.AgentResultResponse
import com.synder.cruise.delivery.dto.AnalystResultRequest
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.external.AgentDocumentWriter
import com.synder.cruise.delivery.external.ReworkModes
import com.synder.cruise.delivery.external.WrittenDocument
import com.synder.cruise.delivery.needshuman.service.PhaseStopLines
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.EarlyReviewersService
import com.synder.cruise.delivery.service.HandledReviewComments
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.delivery.service.OwnedFields
import com.synder.cruise.delivery.service.PhaseTimeline
import com.synder.cruise.delivery.service.PhaseWaitingNotice
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.delivery.service.PrUrls
import com.synder.cruise.delivery.service.RecommendedAssigneeService
import com.synder.cruise.delivery.service.ReviewHandoffService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import java.time.Instant
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * What an agent's result owns on its task, written onto the task as it is once the slow part of filing the result is done
 * — documents committed on GitHub, Jira comments, reviewers asked again. Per repository: the pull request it recorded and
 * the review state a new pull request resets — the answers owed on the old one and its CI-fix sessions among them — what a
 * start-over clears, and the comments a round of fixes handled; on the task, a token problem the re-request ran into. The
 * phase's status and clock are the result's as well, but only while the task is still where the run left it (see
 * [ExternalResultProcessorService]).
 */
private val EXTERNAL_RESULT =
    OwnedFields(
        taskFields = listOf(DeliveryTask::githubTokenError, DeliveryTask::githubTokenErrorAt),
        targetFields =
            listOf(
                DeliveryRepoTarget::prUrl,
                DeliveryRepoTarget::reviewMonitorActive,
                DeliveryRepoTarget::reviewDocGenerated,
                DeliveryRepoTarget::reviewDocAttempts,
                DeliveryRepoTarget::reviewDocFromAgent,
                DeliveryRepoTarget::reviewersRequested,
                DeliveryRepoTarget::recommendedReviewers,
                DeliveryRepoTarget::earlyReviewersRequested,
                DeliveryRepoTarget::reviewCommentsHandled,
                DeliveryRepoTarget::reviewHandledCommentIds,
                DeliveryRepoTarget::attemptDiscarded,
                DeliveryRepoTarget::prState,
                DeliveryRepoTarget::prConflicts,
                DeliveryRepoTarget::prUnresolvedThreads,
                DeliveryRepoTarget::prCiState,
                DeliveryRepoTarget::prReviewRounds,
                DeliveryRepoTarget::reviewOwedCommentIds,
                DeliveryRepoTarget::ciFixAttempts,
            ),
    )

/**
 * Applies an external agent's result to the task lifecycle — the same effects a local session finish
 * has, minus the log scraping: PR URLs and the phase's document arrive structured, so recording them,
 * filing the document, arming the review monitor, moving the phase and (on autopilot) advancing are direct.
 *
 * The filing runs on the copy loaded when the result arrived and takes seconds; what it decided is then written onto the
 * task as it is ([EXTERNAL_RESULT], through [DeliveryTaskWriter.update]) and that copy is never saved — a save wrote
 * every field it held back over whatever had changed meanwhile. The phase's status and clock follow the result only
 * while the task is still where the run left it: in the run's phase, in the status it had when the result arrived, and
 * with the run still claimed. A Stop, a restart or a full rework meanwhile stands, and the log says the result came late.
 */
@Service
class ExternalResultProcessorService(
    private val executionRepository: PhaseExecutionRepository,
    private val taskRepository: DeliveryTaskRepository,
    private val prReviewMonitorService: PrReviewMonitorService,
    private val reviewHandoffService: ReviewHandoffService,
    private val externalAutopilotAdvancerService: ExternalAutopilotAdvancerService,
    private val mapper: ObjectMapper,
    private val phaseTimeline: PhaseTimeline,
    private val documentWriter: AgentDocumentWriter,
    private val settings: DeliverySettingsResolver,
    private val documentReader: PhaseDocumentReader,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val jiraHandoverService: JiraHandoverService,
    /** The conflicts an external analyst's RESEARCH named between the task's sources, posted to Jira and held for a person. */
    private val researchConflicts: ResearchConflicts? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
    /** Who is asked to review a pull request as soon as the result names it; null only in tests that build this by hand. */
    private val earlyReviewersService: EarlyReviewersService? = null,
    /** Says a phase that ended waits for a person; null only in tests that build this by hand. */
    private val phaseWaitingNotice: PhaseWaitingNotice? = null,
    /** Reads the stop lines an agent leaves in what it reports; null only in tests that build this by hand. */
    private val phaseStopLines: PhaseStopLines? = null,
    /** Makes the recommended reviewer the assignee of an issue with none; null only in tests that build this by hand. */
    private val recommendedAssigneeService: RecommendedAssigneeService? = null,
) {
    fun process(
        exec: PhaseExecution,
        request: AgentResultRequest,
    ): AgentResultResponse {
        val task =
            exec.taskId?.let { taskRepository.findById(it).orElse(null) }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "the execution's task no longer exists")
        requireCurrentPhase(exec, task)
        // An analysis run is a PHASE execution too, but its result is a document rather than pull requests
        // and it has its own endpoint. Filing one here would mark the phase approved with nothing written.
        if (exec.kind == ExecutionKind.PHASE && DeliveryPhase.entries.find { it.name == exec.phaseKey }?.isAnalysisPhase == true) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${exec.phaseKey} is an analysis phase — report it to /api/agent/analyst/executions/{id}/result",
            )
        }
        return when (exec.kind) {
            ExecutionKind.PHASE -> processImplement(exec, task, request)
            ExecutionKind.REVIEW_REWORK -> processReviewRework(exec, task, request)
            ExecutionKind.QA_HANDOVER -> processHandover(exec, task, request)
            else -> throw ResponseStatusException(HttpStatus.CONFLICT, "kind ${exec.kind} is not externally executable")
        }
    }

    /**
     * An analyst agent's report on RESEARCH, DESIGN or PLAN: the document (one per repository in scope)
     * is written and committed where a local session would have left it, and the phase then ends exactly
     * as a local one does — WAITING_APPROVAL for a person, or the autopilot straight on to the next phase.
     *
     * A COMPLETED result with no document at all is refused: the document IS the phase, and accepting a
     * phase that produced nothing would hand the next one a ticket to work from and call it analysis.
     */
    fun processAnalyst(
        exec: PhaseExecution,
        request: AnalystResultRequest,
    ): AgentResultResponse {
        val task =
            exec.taskId?.let { taskRepository.findById(it).orElse(null) }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "the execution's task no longer exists")
        requireCurrentPhase(exec, task)
        val phase =
            DeliveryPhase.entries.find { it.name == exec.phaseKey }?.takeIf { it.isAnalysisPhase }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${exec.phaseKey} is not an analysis phase")
        val completed = request.status == "COMPLETED"
        if (completed && request.documents.none { it.content.isNotBlank() }) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "a COMPLETED ${phase.name} needs at least one document — that document is the phase's whole output",
            )
        }
        val owned = EXTERNAL_RESULT.capture(task)
        val arrivedIn = task.phaseStatus
        val written =
            if (completed) {
                documentWriter.write(task, phase, request.documents.filter { it.content.isNotBlank() })
            } else {
                emptyList()
            }
        if (completed) {
            taskLog.append(
                task,
                "\n--- EXTERNAL ANALYST: ${phase.name} complete ---\n" +
                    (request.summary?.takeIf { it.isNotBlank() }?.let { "$it\n" } ?: "") +
                    "Documents: ${written.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "none reached the working copy"}\n---\n",
            )
        } else {
            taskLog.append(task, "\n[external] ${phase.name} failed: ${request.error ?: "no error given"}\n")
        }
        request.logTail?.let { taskLog.append(task, "\n[external log tail]\n$it\n") }
        val outcome =
            writeResult(exec, task, owned, arrivedIn, if (completed) PhaseStatus.WAITING_APPROVAL else PhaseStatus.FAILED)
        close(exec, request.status, request.error)
        // Research that named conflicts between the sources waits for a person, as a local one does.
        val held =
            completed &&
                outcome.ended &&
                phase == DeliveryPhase.RESEARCH &&
                researchConflicts?.afterExternalResearch(task, request.documents.filter { it.content.isNotBlank() }, exec.claimedBy) == true
        // An agent that wrote it cannot go on without a person stops the task: the autopilot then waits.
        if (completed && outcome.ended) phaseStopLines?.afterExternal(task, request.documents, request.summary, exec.claimedBy)
        val advanced =
            if (completed && outcome.ended && !held) {
                externalAutopilotAdvancerService.advanceIfAutopilot(task.id!!)
                taskRepository.findById(task.id!!).orElse(null)?.phase != phase
            } else {
                false
            }
        if (completed && outcome.ended) phaseWaitingNotice?.announce(checkNotNull(task.id), phase)
        return AgentResultResponse(
            documentsSaved = written.map { it.toString() },
            phaseStatus = outcome.status.name,
            taskAdvanced = advanced,
        )
    }

    private fun processImplement(
        exec: PhaseExecution,
        task: DeliveryTask,
        request: AgentResultRequest,
    ): AgentResultResponse {
        val completed = request.status == "COMPLETED"
        val scope = task.scopedTargets(PrimaryRepo.orderOf(settings))
        val documents = request.documents.filter { it.content.isNotBlank() }
        val owned = EXTERNAL_RESULT.capture(task)
        val arrivedIn = task.phaseStatus
        if (completed) {
            // The local contract, validated up front: every reported repo has a PR or a documented no-change.
            request.repos.forEach { r ->
                if (r.prUrl == null && r.noChangeReason.isNullOrBlank()) {
                    throw ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "${r.repo}: a COMPLETED result needs prUrl or noChangeReason",
                    )
                }
            }
            // implement.md is the phase's account of itself, and comes in the result: an agent on an older brief
            // committed it to the branch instead, which the portal no longer reads.
            if (documents.isEmpty()) {
                throw ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "a COMPLETED IMPLEMENT result carries implement.md in `documents`, one per repository (agent brief §5) " +
                        "— committing it to the branch is the old brief",
                )
            }
            if (exec.mode != ExecutionMode.INITIAL) requireKeptPullRequests(exec, task, request)
            // And every document names a repository of the work order — checked before the first Jira comment
            // below, so a refused result leaves nothing behind. So is the GitHub organization the pull requests and
            // the branch documents are in: with none set, the result is refused (409) before anything is written.
            documentWriter.requireInScope(scope, documents)
            GitHubOrgName.require(settings)
            recordPullRequests(task, request)
        } else {
            taskLog.append(task, "\n[external] IMPLEMENT failed: ${request.error ?: "no error given"}\n")
        }
        // Read on COMPLETED only, as for an analysis phase: a failed run's document describes work nobody accepted.
        val written = if (completed) fileImplementDocuments(task, scope, documents, request.summary) else emptyList()
        if (completed) finishStartOver(task, scope, request)
        request.logTail?.let { taskLog.append(task, "\n[external log tail]\n$it\n") }
        val outcome =
            writeResult(exec, task, owned, arrivedIn, if (completed) PhaseStatus.WAITING_APPROVAL else PhaseStatus.FAILED)
        close(exec, request.status, request.error)
        if (!completed) return AgentResultResponse(emptyList(), outcome.status.name, taskAdvanced = false)
        val documentsSaved = written.map { it.toString() }
        if (!outcome.ended) return AgentResultResponse(documentsSaved, outcome.status.name, taskAdvanced = false)
        phaseStopLines?.afterExternal(task, request.documents, request.summary, exec.claimedBy)
        // Before the autopilot moves on: Review starts with the issue's assignee in place.
        recommendedAssigneeService?.afterImplement(task)
        externalAutopilotAdvancerService.advanceIfAutopilot(task.id!!)
        phaseWaitingNotice?.announce(checkNotNull(task.id), DeliveryPhase.IMPLEMENT)
        return AgentResultResponse(
            documentsSaved = documentsSaved,
            phaseStatus = outcome.status.name,
            // Read back rather than assumed: the autopilot may be off, or its advance may have been refused.
            taskAdvanced = taskRepository.findById(task.id!!).orElse(null)?.phase != DeliveryPhase.IMPLEMENT,
        )
    }

    /** The pull requests the result names, armed for review, and the repositories that needed no change, logged. */
    private fun recordPullRequests(
        task: DeliveryTask,
        request: AgentResultRequest,
    ) {
        request.repos.forEach { r ->
            val target = task.repoTargets.find { it.repo == r.repo } ?: return@forEach
            if (r.prUrl != null) {
                val opened = target.prUrl != r.prUrl
                if (opened) {
                    target.reviewersRequested = null
                    // An agent's review summary is about the pull request it was written on — so is the card's PR Info.
                    target.reviewDocFromAgent = false
                    target.forgetPrStatus()
                    HandledReviewComments.onPullRequest(target, r.prUrl)
                }
                target.prUrl = r.prUrl
                target.reviewMonitorActive = true
                target.reviewDocGenerated = false
                target.reviewDocAttempts = 0
                // Asked when the task enters Review, after the reviewers the settings name.
                recordRecommendation(target, r.recommendedReviewers)
                // Told once per pull request: a later result naming the same one has nothing new to say.
                if (opened) notifierService?.notify(NotificationEvent(EventType.PR_OPENED, task, mapOf("repo" to r.repo, "prUrl" to r.prUrl)))
                // Written with the result, whose own write carries the mark and the token problem.
                earlyReviewersFor(task, target)
            } else {
                taskLog.append(task, "\n[external] ${r.repo}: no change needed — ${r.noChangeReason}\n")
            }
        }
    }

    /** The early reviewers of [target]'s new pull request ([EarlyReviewersService]); never fatal to the result. */
    private fun earlyReviewersFor(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        try {
            earlyReviewersService?.requestFor(task, target)
        } catch (e: Exception) {
            logger.warn { "external: early reviewers failed for ${task.issueKey}/${target.repo}: ${e.message}" }
        }
    }

    /**
     * The reviewers the agent recommends for [target]'s pull request, as it [sent] them: left out (an agent on the old
     * brief), the last result's recommendation stands; sent empty, there is none.
     */
    private fun recordRecommendation(
        target: DeliveryRepoTarget,
        sent: String?,
    ) {
        sent ?: return
        target.recommendedReviewers = RecommendedReviewers.format(RecommendedReviewers.parse(sent))
    }

    /** Files the implement.md each repository sent, and says on the task what landed. */
    private fun fileImplementDocuments(
        task: DeliveryTask,
        scope: List<DeliveryRepoTarget>,
        documents: List<AgentDocument>,
        summary: String?,
    ): List<WrittenDocument> {
        val written = documentWriter.writeOnPushedBranch(task, DeliveryPhase.IMPLEMENT, scope, documents)
        val filed = written.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "none could be filed — see the server log"
        taskLog.append(
            task,
            "\n--- EXTERNAL AGENT: IMPLEMENT complete ---\n" +
                (summary?.takeIf { it.isNotBlank() }?.let { "$it\n" } ?: "") +
                "Documents: $filed\n---\n",
        )
        return written
    }

    private fun processReviewRework(
        exec: PhaseExecution,
        task: DeliveryTask,
        request: AgentResultRequest,
    ): AgentResultResponse {
        val completed = request.status == "COMPLETED"
        val target = task.repoTargets.find { it.repo == exec.repo }
        val documents = request.documents.filter { it.content.isNotBlank() }
        val source = ReworkModes.decode(mapper, exec.payloadFeedback)?.source ?: FeedbackSource.PR_COMMENTS
        // Every refusal comes before anything is written, filed or asked of a reviewer — a GitHub organization that is not
        // set among them: the round's reviewers are asked again in it.
        if (completed) requireSamePullRequest(exec, target, request)
        if (completed && target != null) documentWriter.requireInScope(listOf(target), documents)
        if (completed) GitHubOrgName.require(settings)
        val owned = EXTERNAL_RESULT.capture(task)
        val arrivedIn = task.phaseStatus
        val written =
            if (completed && target != null && documents.isNotEmpty()) {
                documentWriter.writeOnPushedBranch(task, DeliveryPhase.REVIEW, listOf(target), documents)
            } else {
                emptyList()
            }
        if (completed) {
            // The agent's review.md is the phase document now: the end of Review runs no summary for this repository.
            if (written.any { it.filename == PhaseDocuments.of(DeliveryPhase.REVIEW) }) target?.reviewDocFromAgent = true
            taskLog.append(task, reviewRoundLog(exec.repo, request, written))
            // Only a round of pull-request comments marks comments handled and asks the commenters to look again: the
            // operator's request and a red build answered nobody on the pull request.
            if (source == FeedbackSource.PR_COMMENTS) {
                prReviewMonitorService.completeExternalRework(
                    task,
                    exec.repo!!,
                    ReworkModes.watermarkOf(mapper, exec.payloadGuidance),
                    ReworkModes.commentIdsOf(mapper, exec.payloadGuidance),
                )
            }
            // A round whose change departs from the plan, or that cannot go on without a person, stops the task.
            phaseStopLines?.afterExternal(task, request.documents, request.summary, exec.claimedBy)
            // Somebody the round's fixes call for is asked as they land, not on the monitor's next pass.
            val recommended = request.repos.find { it.repo.equals(exec.repo, ignoreCase = true) }?.recommendedReviewers
            if (target != null && recommended != null) {
                recordRecommendation(target, recommended)
                reviewHandoffService.requestReviewFor(task, target)
            }
        } else {
            taskLog.append(task, "\n[external] review rework failed: ${request.error ?: "no error given"}\n")
        }
        // The task waits for a person only when nothing else of it is out with an agent — another repository's round
        // may be. A failed round fails the phase then, so the card offers Retry instead of a phase that looks busy.
        val othersOpen =
            executionRepository
                .findByTaskIdAndWorkerIdAndStateIn(task.id!!, EXTERNAL_WORKER_ID, listOf(ExecutionState.PENDING, ExecutionState.CLAIMED))
                .any { it.id != exec.id }
        val status =
            when {
                othersOpen -> PhaseStatus.RUNNING
                completed -> PhaseStatus.WAITING_APPROVAL
                else -> PhaseStatus.FAILED
            }
        // The phase's clock stops when its last round does, not when the first of several comes back.
        val outcome = writeResult(exec, task, owned, arrivedIn, status, stopClock = !othersOpen)
        close(exec, request.status, request.error)
        // The monitor, not a result, moves a task out of Review.
        return AgentResultResponse(written.map { it.toString() }, outcome.status.name, taskAdvanced = false)
    }

    /**
     * A QA hand-over's answer ([JiraHandoverService]): composed into Notes for QA and Migration config, written, and the
     * task moved on — or, from an agent that could not answer, handed to a local session. Nothing is pushed or filed: the
     * run's whole deliverable is the lists, and a COMPLETED result without them is refused before anything happens.
     */
    private fun processHandover(
        exec: PhaseExecution,
        task: DeliveryTask,
        request: AgentResultRequest,
    ): AgentResultResponse {
        val completed = request.status == "COMPLETED"
        val answer = request.handover
        if (completed && answer == null) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "a QA_HANDOVER result carries `handover`, with the lists its work order names in rules.handover.lists",
            )
        }
        val agent = exec.claimedBy ?: "unknown"
        close(exec, request.status, request.error)
        // Taken back while it was filed — a Stop: the hand-over is over, and nothing of this answer is written.
        if (exec.state != ExecutionState.COMPLETED && exec.state != ExecutionState.FAILED) {
            return AgentResultResponse(emptyList(), task.phaseStatus.name, taskAdvanced = false)
        }
        request.summary?.takeIf { it.isNotBlank() }?.let { taskLog.append(task, "\n[external] $agent: $it\n") }
        if (!completed) {
            jiraHandoverService.runLocally(task.id!!, "agent $agent could not hand it over: ${request.error ?: "no reason given"}")
            return AgentResultResponse(emptyList(), PhaseStatus.RUNNING.name, taskAdvanced = false)
        }
        val outcome = jiraHandoverService.completeFromAgent(task.id!!, answer!!, agent)
        val now = taskRepository.findById(task.id!!).orElse(null)?.phaseStatus ?: task.phaseStatus
        // Fields that landed are not yet a task that moved: the move after them can still fail, and says so in `error`.
        val advanced = outcome != null && outcome.jiraWritten && outcome.error == null
        return AgentResultResponse(emptyList(), now.name, taskAdvanced = advanced, handover = outcome)
    }

    /** What writing a result left the task in, and whether the result ended the run's phase or came too late to. */
    private data class Written(
        val status: PhaseStatus,
        val ended: Boolean,
    )

    /**
     * Writes what the result decided onto the task as it is now: the [EXTERNAL_RESULT] fields it changed on [worked] since
     * [owned] was captured, then [status] and — when [stopClock] — the phase's finish on its clock, those two only while the
     * task is still where the run left it ([whyLate]). The clock stops on a failure too, like a local session's finish: a
     * phase that ended badly still ended. Stamped before any autopilot advance: once that runs, the task's phase names the
     * NEXT phase. A task that is gone keeps nothing and answers [status].
     */
    private fun writeResult(
        exec: PhaseExecution,
        worked: DeliveryTask,
        owned: OwnedFields.Captured,
        arrivedIn: PhaseStatus,
        status: PhaseStatus,
        stopClock: Boolean = true,
    ): Written {
        var late: String? = null
        val now =
            taskWriter.update(worked.id!!) { fresh ->
                owned.applyChanges(worked, fresh)
                late = whyLate(exec, fresh, arrivedIn)
                if (late == null) {
                    fresh.phaseStatus = status
                    if (stopClock) phaseTimeline.stampCompleted(fresh)
                }
                fresh.phaseStatus
            } ?: return Written(status, ended = false)
        late?.let { why ->
            taskLog.append(
                worked.id!!,
                "\n[external] the ${exec.phaseKey} result came after the task changed ($why): what it reported is recorded, " +
                    "the phase is left as it is\n",
            )
            logger.info { "external: ${worked.issueKey} ${exec.phaseKey} result came late — $why" }
        }
        return Written(now, ended = late == null)
    }

    /**
     * Why [fresh] is no longer where the run left it — moved to another phase, stopped or restarted, or the run itself taken
     * back (a Stop, a full rework or a fresh dispatch abandons it) — or null when it still is.
     */
    private fun whyLate(
        exec: PhaseExecution,
        fresh: DeliveryTask,
        arrivedIn: PhaseStatus,
    ): String? =
        when {
            fresh.phase.name != exec.phaseKey -> "it is in ${fresh.phase} now"
            fresh.phaseStatus != arrivedIn -> "it is ${fresh.phaseStatus} now"
            executionRepository.findById(exec.id!!).orElse(null)?.state != ExecutionState.CLAIMED -> "the run was taken back meanwhile"
            else -> null
        }

    /**
     * A round of review fixes is pushed to the pull request it was handed. A `prUrl` naming another one means the
     * agent opened a second pull request, which nothing here would ever watch — refused, so the agent hears about
     * it instead of the fixes quietly landing where no reviewer looks.
     */
    private fun requireSamePullRequest(
        exec: PhaseExecution,
        target: DeliveryRepoTarget?,
        request: AgentResultRequest,
    ) {
        request.repos
            .filter { it.repo.equals(exec.repo, ignoreCase = true) && it.prUrl != null }
            .forEach { r ->
                if (PrUrls.numberOf(r.prUrl) != PrUrls.numberOf(target?.prUrl)) {
                    throw ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "${r.repo}: a review round pushes to the existing pull request " +
                            "${target?.prUrl ?: "(none recorded)"} — do not open a new one",
                    )
                }
            }
    }

    /** What a round did, for the task's log: its summary, where its fixes went, and the document that landed. */
    private fun reviewRoundLog(
        repo: String?,
        request: AgentResultRequest,
        written: List<WrittenDocument>,
    ): String =
        buildString {
            append("\n--- EXTERNAL AGENT: review round on $repo complete ---\n")
            request.summary?.takeIf { it.isNotBlank() }?.let { append("$it\n") }
            request.repos.filter { it.repo.equals(repo, ignoreCase = true) }.forEach { r ->
                when {
                    r.prUrl != null -> append("${r.repo}: fixes pushed to ${r.prUrl}\n")
                    !r.noChangeReason.isNullOrBlank() -> append("${r.repo}: nothing pushed — ${r.noChangeReason}\n")
                }
            }
            append("Review summary: ${written.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "none filed"}\n---\n")
        }

    /**
     * A result belongs to the phase its run was handed out for. A task that has moved on — an operator restarted it —
     * abandoned that run already; this is the second guard, for a result that raced the abandon. The run is closed on
     * the way out: left claimed, its lease would requeue it for a phase the task is no longer in, where it would sit as
     * open work nothing ever takes, holding Review and every round of fixes behind it.
     */
    private fun requireCurrentPhase(
        exec: PhaseExecution,
        task: DeliveryTask,
    ) {
        if (exec.phaseKey != task.phase.name) {
            exec.state = ExecutionState.ABANDONED
            exec.error = "the task moved on to ${task.phase} before this result arrived"
            exec.claimToken = null
            exec.finishedAt = Instant.now()
            executionRepository.save(exec)
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} is in ${task.phase} now, not ${exec.phaseKey} — this result is for work that was replaced",
            )
        }
    }

    /**
     * A rework amends or restarts the pull request it was given, and every link to it — in Jira, on the card, in the
     * reviewers' inboxes — has to keep working: a result naming another pull request is refused before anything is
     * recorded.
     */
    private fun requireKeptPullRequests(
        exec: PhaseExecution,
        task: DeliveryTask,
        request: AgentResultRequest,
    ) {
        request.repos.filter { it.prUrl != null }.forEach { r ->
            val recorded = task.repoTargets.find { it.repo.equals(r.repo, ignoreCase = true) }?.prUrl ?: return@forEach
            if (PrUrls.numberOf(r.prUrl) != PrUrls.numberOf(recorded)) {
                throw ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "${r.repo}: a ${exec.mode} keeps pull request $recorded — push to it instead of opening a new one",
                )
            }
        }
    }

    /**
     * The portal's half of a start-over the agent did: the branch's documents put back where the reset took them away,
     * the stale review summary removed, every comment on the pull request — all about the discarded code — marked
     * handled, and the discarded mark cleared. A repository that now needs no change had its pull request closed by the
     * agent; the portal stops tracking it.
     */
    private fun finishStartOver(
        task: DeliveryTask,
        scope: List<DeliveryRepoTarget>,
        request: AgentResultRequest,
    ) {
        val earlierNames = PhaseDocuments.before(DeliveryPhase.IMPLEMENT, task.phasesList())
        val reviewDoc = listOfNotNull(PhaseDocuments.of(DeliveryPhase.REVIEW))
        scope.filter { it.attemptDiscarded }.forEach { target ->
            val row = request.repos.find { it.repo.equals(target.repo, ignoreCase = true) }
            if (row?.prUrl == null) {
                taskLog.append(
                    task,
                    "\n[external] ${target.repo}: started over and needs no change — pull request ${target.prUrl ?: "(none)"} is no longer tracked\n",
                )
                target.prUrl = null
                target.reviewMonitorActive = false
                target.forgetPrStatus()
            } else {
                val earlier = documentReader.read(task.issueKey, target.repo, target.branch, earlierNames)
                val touched = documentWriter.ensureOnBranch(task, target, earlier, reviewDoc)
                if (touched.isNotEmpty()) {
                    taskLog.append(
                        task,
                        "\n[external] ${target.repo}: documents put back on the branch after the start-over — ${touched.joinToString(", ")}\n",
                    )
                }
                prReviewMonitorService.markAllCommentsHandled(task, target)
            }
            target.attemptDiscarded = false
        }
    }

    /**
     * The run record's own ending: terminal state, no claim token left, so a late call gets its 409 — written only while
     * the run is still claimed under the token the result came with ([PhaseExecutionRepository.closeClaim]). [exec] is the
     * copy read when the result arrived, and saving it wrote that over whatever took the run back meanwhile: a Stop, a full
     * rework or an expired lease abandons it, and the run stays as that left it, reason and all.
     */
    private fun close(
        exec: PhaseExecution,
        status: String,
        error: String?,
    ) {
        val state = if (status == "COMPLETED") ExecutionState.COMPLETED else ExecutionState.FAILED
        val now = Instant.now()
        val closed = exec.claimToken?.let { token -> executionRepository.closeClaim(exec.id!!, token, state, error, now) } ?: 0
        if (closed == 0) {
            logger.info { "external: ${exec.issueKey} ${exec.phaseKey} run ${exec.id} was taken back before its result was filed — left as it is" }
            return
        }
        exec.state = state
        exec.error = error
        exec.claimToken = null
        exec.finishedAt = now
    }
}
