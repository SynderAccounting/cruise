package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.isAnalysisPhase
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.AgentClaimResponse
import com.synder.cruise.delivery.dto.AgentExecutionStatus
import com.synder.cruise.delivery.dto.AgentExecutionSummary
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.dto.AgentResultResponse
import com.synder.cruise.delivery.dto.AgentSkillsReport
import com.synder.cruise.delivery.dto.AnalystClaimResponse
import com.synder.cruise.delivery.dto.AnalystResultRequest
import com.synder.cruise.delivery.dto.QaAgentApproveResponse
import com.synder.cruise.delivery.dto.QaAgentResultRequest
import com.synder.cruise.delivery.dto.QaAgentResultResponse
import com.synder.cruise.delivery.dto.QaAvailableTask
import com.synder.cruise.delivery.dto.QaStartResponse
import com.synder.cruise.delivery.external.AgentBriefs
import com.synder.cruise.delivery.external.AgentClaimPayloadBuilder
import com.synder.cruise.delivery.external.QaAgentActivity
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.JiraImageStore
import com.synder.cruise.delivery.service.JiraPhaseContextReader
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.snapshot.RunFacts
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

/**
 * The pull protocol's server side: what an authenticated external agent may see (phase-scoped
 * discovery), take (claim → lease), and report (heartbeat, log, result). Everything item-scoped is
 * guarded by the claim token, so an operator abort (which nulls it) turns any late write into a 409.
 *
 * One service behind three surfaces, because the protocol is one: [AgentApiController] for IMPLEMENT and
 * its reworks, [com.synder.cruise.delivery.external.controller.AnalystAgentApiController] for the analysis
 * phases, [com.synder.cruise.delivery.external.controller.QaAgentApiController] for QA. What differs between
 * them is the work order and the report, not the claim, the lease or the registry check.
 */
@Service
class AgentApiService(
    private val executionRepository: PhaseExecutionRepository,
    private val taskRepository: DeliveryTaskRepository,
    private val agentRepository: DeliveryAgentRepository,
    private val settings: DeliverySettingsResolver,
    private val payloadBuilder: AgentClaimPayloadBuilder,
    private val externalResultProcessorService: ExternalResultProcessorService,
    private val jiraImageStore: JiraImageStore,
    private val qaAgentService: QaAgentService,
    private val taskLog: TaskLog,
    /** Whether the task's phases read the snapshot of its sources; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** What QA agents say they are doing — their heartbeats, and the log chunks already written; a test may pass its own. */
    private val qaActivity: QaAgentActivity = QaAgentActivity(),
    /** What a claimed run's record says it runs on ([RunFacts]); null only in tests that build this by hand. */
    private val runFacts: RunFacts? = null,
    /** What an agent says it has, and what its claim's log line says of it ([AgentSkills]); null only in tests that build this by hand. */
    private val agentSkills: AgentSkills? = null,
) {
    fun availableImplement(): List<AgentExecutionSummary> {
        requirePhase(DeliveryPhase.IMPLEMENT.name)
        // By phase key, not merely by kind: the analysis phases are PHASE executions as well, and an
        // implement agent offered one would either be refused on the claim or — if it happens to serve
        // that phase too — be handed an analysis run through the wrong work order.
        return available(ExecutionKind.PHASE) { it == DeliveryPhase.IMPLEMENT.name }
    }

    fun availableReview(): List<AgentExecutionSummary> {
        requirePhase(DeliveryPhase.REVIEW.name)
        return available(ExecutionKind.REVIEW_REWORK) { true }
    }

    /**
     * The QA hand-over queue: work orders asking for what goes into Notes for QA and Migration config, for agents serving
     * REVIEW — the hand-over is how REVIEW ends. A queue of its own, so an agent on a brief that predates it never sees
     * one: its order waits for nobody, and the portal does it locally once the wait is over.
     */
    fun availableHandover(): List<AgentExecutionSummary> {
        requirePhase(DeliveryPhase.REVIEW.name)
        return available(ExecutionKind.QA_HANDOVER) { true }
    }

    /**
     * The analysis queue — RESEARCH, DESIGN and PLAN runs waiting for an analyst agent, narrowed to the
     * ones this agent declared. Like the QA queue, the gate is per call rather than per endpoint: an agent
     * registered for RESEARCH alone should see research runs and not be refused outright.
     */
    fun availableAnalyst(): List<AgentExecutionSummary> {
        val served = servedAnalysisPhases()
        if (served.isEmpty()) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "this agent is not enabled for any analysis phase")
        }
        return available(ExecutionKind.PHASE) { key -> served.any { it.name == key } }
    }

    /**
     * The QA queue and its reports. Every other queue is gated on its own phase; this one spans three, so
     * the gate is per call: the queue lists only the QA phases this agent declared, the deploy is
     * PREPARATION's alone, and a report is gated on the phase the agent named in the path. The work is
     * not claimed, so there is no lease and no token on the way back — [QaAgentService] guards on the
     * task's own state instead.
     */
    fun availableQa(): List<QaAvailableTask> {
        val served = servedQaPhases()
        if (served.isEmpty()) throw ResponseStatusException(HttpStatus.FORBIDDEN, "this agent serves no QA phase")
        return qaAgentService.available().filter { it.phase in served }
    }

    fun qaStart(
        taskId: UUID,
        testServerNumber: Int?,
    ): QaStartResponse {
        requirePhase(DeliveryPhase.PREPARATION.name)
        return qaAgentService.startDeploy(taskId, testServerNumber, callerName())
    }

    /**
     * A report on [phase], which the agent names rather than the server inferring it. The registry decides
     * whether this agent may report on that phase at all; the task then has to actually be in it.
     *
     * A mismatch is worth its own answer and not a silent success: a QA phase is approved by a person while
     * the agent is still working, so "I tested Testing" arriving at a task already in Test result means the
     * verdict is about a phase that is over. Filed under the task's current phase it would look like a
     * report nobody wrote, and it would hide the task from the queue for the phase it really is in.
     */
    fun qaResult(
        taskId: UUID,
        phase: DeliveryPhase,
        request: QaAgentResultRequest,
    ): QaAgentResultResponse {
        requirePhase(phase.name)
        val task =
            taskRepository.findById(taskId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
            }
        if (task.phase != phase) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} is in ${task.phase}, not $phase — report on the phase the task is in",
            )
        }
        // The report ends the agent's work on the phase — or hands the task to people: what it said about it is over.
        return qaAgentService.submitResult(taskId, request).also { qaActivity.forget(taskId) }
    }

    /**
     * A QA person's Approve of [phase], relayed by the agent ([QaAgentService.approveFor]). The phase is named in the path
     * for the reason a report names it: a person may have approved it on the card meanwhile, and approving "whatever phase
     * the task is in now" would approve one nobody decided on. Without [approvedBy] there is nobody to credit: a 400 before
     * anything else is asked.
     */
    fun qaApprove(
        taskId: UUID,
        phase: DeliveryPhase,
        approvedBy: String?,
    ): QaAgentApproveResponse {
        val person =
            approvedBy?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "approvedBy is required — the email of the QA person who decided")
        requirePhase(phase.name)
        val agent = callerName() ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "this token belongs to no registered agent")
        val task =
            taskRepository.findById(taskId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
            }
        if (task.phase != phase) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} is in ${task.phase}, not $phase — that phase was approved or left meanwhile",
            )
        }
        // The phase is approved: what the agents said about it is over.
        return qaAgentService.approveFor(task, person, agent).also { qaActivity.forget(taskId) }
    }

    /**
     * Lines of a QA agent's own log about [phase], onto the task's log ([writeLog], the IMPLEMENT log's writer), every line
     * marked as the agent's ([QaAgentActivity.marked]); a 409 when the task is in another phase ([qaTaskOn]). Two things
     * differ from the IMPLEMENT log, both because no claim stands behind it.
     * A retry is not a 409 here — there is no token to go stale — so a chunk whose [seq] this agent already sent on the
     * phase is dropped instead of written twice ([QaAgentActivity.admitChunk]). And the lines are not the phase's activity:
     * no session of the agent's runs on the task, and a side session that does — a QA rework, Merge conflicts — has to stay
     * measurable by its own silence, which the idle watchdog reads.
     *
     * Bounded as written, since that is what lands in the task's row: a chunk is at most [QaAgentActivity.CHUNK_MAX_BYTES]
     * with the mark on each of its lines, and a task's QA phase takes at most [QaAgentActivity.PHASE_BUDGET_BYTES] of its
     * agents' logs. Past either it is a 413, an empty chunk a 400, and none of them is written or takes its seq: both are
     * decided before the seq is. The IMPLEMENT log keeps its own contract, which has neither.
     */
    fun qaLog(
        taskId: UUID,
        phase: DeliveryPhase,
        seq: Long,
        chunk: String,
    ) {
        if (chunk.isEmpty()) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "chunk is empty — send the lines to log")
        val agent = callerName() ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "this token belongs to no registered agent")
        val bytes = QaAgentActivity.markedLength(agent, chunk)
        if (bytes > QaAgentActivity.CHUNK_MAX_BYTES) {
            throw ResponseStatusException(
                HttpStatus.CONTENT_TOO_LARGE,
                "a log chunk may be at most 64 KB as written — ${QaAgentActivity.CHUNK_MAX_BYTES} bytes of UTF-8, counting the " +
                    "\"${QaAgentActivity.linePrefix(agent)}\" before each line — and this one comes to $bytes; send it in smaller chunks. " +
                    "Nothing of it was written, and its seq is free",
            )
        }
        val task = qaTaskOn(taskId, phase, "its lines were not written")
        val id = task.id!!
        val written = bytes.toInt()
        when (qaActivity.admitChunk(id, phase, agent, seq, written)) {
            QaAgentActivity.Admission.ALREADY_WRITTEN -> return
            QaAgentActivity.Admission.OVER_BUDGET -> throw ResponseStatusException(
                HttpStatus.CONTENT_TOO_LARGE,
                "this phase's log budget is used up — ${task.issueKey}'s ${task.phase} takes 2 MB of written log lines " +
                    "(${QaAgentActivity.PHASE_BUDGET_BYTES} bytes); nothing of this chunk was written, and its seq is free. " +
                    "Put the rest in your report's document",
            )
            QaAgentActivity.Admission.WRITE -> Unit
        }
        try {
            writeLog(id, QaAgentActivity.marked(agent, chunk), activity = false)
        } catch (e: Exception) {
            // Not written: the retry this failure brings has to be, and the budget did not take it.
            qaActivity.releaseChunk(id, phase, agent, seq, written)
            throw e
        }
    }

    /**
     * A QA agent saying it is working on [phase] now, with [note] on what it is doing — for the card
     * ([QaAgentActivity.workingOn]). Records it and nothing else: it holds nothing, renews nothing and moves nothing. A
     * phase the agent has reported on is over for it, and a heartbeat about it is a 409, so it never brings the badge back.
     */
    fun qaHeartbeat(
        taskId: UUID,
        phase: DeliveryPhase,
        note: String?,
    ) {
        val agent = callerName() ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "this token belongs to no registered agent")
        val task = qaTaskOn(taskId, phase, "the heartbeat was not recorded")
        if (task.qaAgentResolutionPhase == phase) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey}: you reported on $phase already, so your work on it is over — the heartbeat was not recorded",
            )
        }
        qaActivity.heard(task.id!!, phase, agent, note)
    }

    /**
     * The task a QA agent's log line or heartbeat about [phase] is for, while the agent may still speak about that phase: it
     * serves the phase — checked before the task is looked up, so a refused agent learns nothing about which ids exist —
     * and the task is in it, and not handed over to people. A phase approved meanwhile is a 409, as a report on it is:
     * what the agent says about it must not land in the next phase, nor take that phase's seqs. [notDone] says what did not
     * happen.
     */
    private fun qaTaskOn(
        taskId: UUID,
        phase: DeliveryPhase,
        notDone: String,
    ): DeliveryTask {
        requirePhase(phase.name)
        val task =
            taskRepository.findById(taskId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
            }
        val refusal =
            when {
                !task.phase.isQaPhase -> "${task.issueKey} is in ${task.phase} — it has left QA"
                task.qaHandedOverAt != null -> "${task.issueKey} was handed over to people — nothing more to do on it"
                task.phase != phase -> "${task.issueKey} is in ${task.phase}, not $phase — that phase was approved or left meanwhile"
                else -> null
            }
        if (refusal != null) throw ResponseStatusException(HttpStatus.CONFLICT, "$refusal; $notDone")
        return task
    }

    /** The QA phases this agent declared in the registry; empty for an agent that serves none. */
    private fun servedQaPhases(): Set<DeliveryPhase> = servedPhasesOf(PhaseGroup.QA)

    /** The analysis phases this agent declared in the registry; empty for an agent that serves none. */
    private fun servedAnalysisPhases(): Set<DeliveryPhase> = servedPhasesOf(PhaseGroup.ANALYSIS)

    private fun servedPhasesOf(group: PhaseGroup): Set<DeliveryPhase> {
        val agent = callerName()?.let { agentRepository.findByName(it) } ?: return emptySet()
        return group.phases.filter { it.name in agent.phasesSet() }.toSet()
    }

    /** The registry name of the agent making this call. */
    private fun callerName(): String? = SecurityContextHolder.getContext().authentication?.name

    /** The phases the agent making this call was registered for — what its brief covers ([AgentBriefs.forPhases]). */
    fun servedPhases(): Set<String> {
        val agent =
            callerName()?.let { agentRepository.findByName(it) }
                ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "this token belongs to no registered agent")
        return agent.phasesSet()
    }

    /** The registry is also authorization: an agent only sees and claims the phases it declared. */
    private fun requirePhase(phase: String) {
        val name = SecurityContextHolder.getContext().authentication?.name
        val agent = name?.let { agentRepository.findByName(it) }
        if (agent == null || phase !in agent.phasesSet()) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "this agent is not enabled for $phase")
        }
    }

    private fun phaseOf(exec: PhaseExecution): String =
        when (exec.kind) {
            ExecutionKind.PHASE -> exec.phaseKey
            ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_HANDOVER -> "REVIEW"
            else -> throw ResponseStatusException(HttpStatus.CONFLICT, "kind ${exec.kind} is not externally executable")
        }

    private fun available(
        kind: ExecutionKind,
        phaseKeys: (String) -> Boolean,
    ): List<AgentExecutionSummary> =
        executionRepository
            .findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, kind)
            .filter { phaseKeys(it.phaseKey) }
            // A run assigned to one agent is invisible to the others: offering work nobody else may
            // claim would just teach every agent to poll and fail.
            .filter { it.requiredAgent == null || it.requiredAgent == callerName() }
            .mapNotNull { exec ->
                val task = exec.taskId?.let { taskRepository.findById(it).orElse(null) }
                // A run the task has moved on from was replaced: offering it would only earn the agent a refused claim, and
                // left pending it would read as open work forever. Closed here, where it is first seen.
                if (task != null && task.phase.name != exec.phaseKey) {
                    exec.state = ExecutionState.ABANDONED
                    exec.error = "the task moved on to ${task.phase}"
                    exec.finishedAt = Instant.now()
                    executionRepository.save(exec)
                    return@mapNotNull null
                }
                // A phase that reads the snapshot of its task's sources waits for the one being collected — minutes at most.
                if (task != null && kind == ExecutionKind.PHASE && snapshotReadingService?.holdsBack(task, exec.createdAt) == true) {
                    return@mapNotNull null
                }
                AgentExecutionSummary(
                    executionId = exec.id!!,
                    issueKey = exec.issueKey,
                    summary = task?.summary ?: "",
                    repos = task?.repoTargets?.map { it.repo } ?: listOfNotNull(exec.repo),
                    attempt = exec.attempt,
                    createdAt = exec.createdAt,
                    mode = exec.mode.name,
                )
            }

    /** Takes run [id]; [report] is what the agent says it has, kept on its row ([AgentSkills.record]). */
    @Transactional
    fun claim(
        id: UUID,
        report: AgentSkillsReport? = null,
    ): AgentClaimResponse = payloadBuilder.build(lease(id, analysis = false, report))

    /** The same claim, for the analysis queue — a work order shaped by the document rather than by a PR. */
    @Transactional
    fun claimAnalyst(
        id: UUID,
        report: AgentSkillsReport? = null,
    ): AnalystClaimResponse = payloadBuilder.buildAnalyst(lease(id, analysis = true, report))

    /**
     * Takes the run: the guards, then the lease that makes it this agent's until it reports or expires.
     *
     * [analysis] is which queue is asking. Each hands out its own work order, so a run claimed through the
     * other one would be answered with a payload its agent cannot act on — checked before anything is
     * written, so a misdirected claim leaves the run in the queue rather than relying on a rollback.
     *
     * What the agent says it has ([report]) is kept, and a phase that runs with skills gets a line on its task's log saying
     * whether the agent has the ones the phase uses ([AgentSkills.claimLine]).
     */
    private fun lease(
        id: UUID,
        analysis: Boolean,
        report: AgentSkillsReport?,
    ): PhaseExecution {
        val exec =
            executionRepository.findByIdForUpdate(id)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        if (exec.state != ExecutionState.PENDING || exec.workerId != EXTERNAL_WORKER_ID) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "execution is ${exec.state}, not claimable")
        }
        val task = exec.taskId?.let { taskRepository.findById(it).orElse(null) }
        if (task != null && task.phase.name != exec.phaseKey) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${exec.issueKey} is in ${task.phase} now — this run was replaced")
        }
        if ((analysisPhaseOf(exec) != null) != analysis) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                if (analysis) {
                    "${exec.phaseKey} is not an analysis phase — claim it at /api/agent/executions/{id}/claim"
                } else {
                    "${exec.phaseKey} is an analysis phase — claim it at /api/agent/analyst/executions/{id}/claim"
                },
            )
        }
        requirePhase(phaseOf(exec))
        // The assignment is a decision, not a hint: a manager who named an agent must not have the work
        // taken by whichever one polled first.
        exec.requiredAgent?.let { required ->
            if (required != callerName()) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "this execution is assigned to agent \"$required\"")
            }
        }
        val reported = agentSkills?.record(callerName(), report)
        val leaseMinutes = settings.getInt(DeliverySettingKeys.EXTERNAL_LEASE_MINUTES, 120)
        exec.state = ExecutionState.CLAIMED
        exec.claimedBy = SecurityContextHolder.getContext().authentication?.name
        exec.claimToken = UUID.randomUUID().toString()
        exec.leaseExpiresAt = Instant.now().plus(leaseMinutes.toLong(), ChronoUnit.MINUTES)
        exec.startedAt = Instant.now()
        val claimed = executionRepository.save(exec)
        // The work order reads its settings now: the run's drift from its snapshot version is worked out now too. Never fails the claim.
        runFacts?.atClaim(claimed)
        if (task != null && exec.kind != ExecutionKind.QA_HANDOVER) {
            agentSkills?.claimLine(task, callerName(), reported)?.let { line -> taskLog.append(requireNotNull(task.id), line) }
        }
        return claimed
    }

    /** The execution's phase when it is an analysis one, else null — which queue owns it. */
    private fun analysisPhaseOf(exec: PhaseExecution): DeliveryPhase? =
        DeliveryPhase.entries
            .find { it.name == exec.phaseKey }
            ?.takeIf { exec.kind == ExecutionKind.PHASE && it.isAnalysisPhase }

    /**
     * Moves the lease of run [id] on while it is still claimed under [claimToken]. One statement on the lease alone
     * ([PhaseExecutionRepository.extendLease]), the run not read first: a copy read and saved would put a run a Stop took
     * back meanwhile back to CLAIMED. A claim that is not live any more is answered as [liveClaim] answers it. What the
     * agent says it has ([report]) is kept once the lease has moved on.
     */
    fun heartbeat(
        id: UUID,
        claimToken: String,
        report: AgentSkillsReport? = null,
    ) {
        val leaseMinutes = settings.getInt(DeliverySettingKeys.EXTERNAL_LEASE_MINUTES, 120)
        val now = Instant.now()
        val extended = executionRepository.extendLease(id, claimToken, now.plus(leaseMinutes.toLong(), ChronoUnit.MINUTES), now)
        if (extended == 0) throw staleClaim()
        agentSkills?.record(callerName(), report)
    }

    fun appendLog(
        id: UUID,
        claimToken: String,
        chunk: String,
    ) {
        val exec = liveClaim(id, claimToken)
        val taskId = exec.taskId ?: return
        // The run is the phase's session, so what it says is the phase's activity.
        writeLog(taskId, chunk, activity = true)
    }

    /**
     * Where every agent's log lines go — an IMPLEMENT or analyst run's ([appendLog]) and a QA agent's ([qaLog]): onto the
     * task's log, one statement on the row per chunk and nothing loaded, since an agent streams its log for as long as it
     * works. [activity] also stamps the task's last activity, which the idle watchdog measures a session's silence from.
     */
    private fun writeLog(
        taskId: UUID,
        text: String,
        activity: Boolean,
    ) = taskLog.append(taskId, text, activity)

    fun result(
        id: UUID,
        request: AgentResultRequest,
    ): AgentResultResponse {
        val exec =
            executionRepository.findById(id).orElse(null)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        // Idempotency: the same terminal call again is a quiet success — answered the way the analyst's is.
        if (exec.state == ExecutionState.COMPLETED || exec.state == ExecutionState.FAILED) {
            return AgentResultResponse(documentsSaved = emptyList(), phaseStatus = exec.state.name, taskAdvanced = false)
        }
        if (exec.claimToken == null || exec.claimToken != request.claimToken) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "stale or missing claim token")
        }
        return externalResultProcessorService.process(exec, request)
    }

    /**
     * The analysis phases' terminal call: the document, or the reason there is none. Guarded exactly like
     * [result] — a repeated terminal call is a quiet success, and a claim an operator has cut short is a 409.
     */
    fun analystResult(
        id: UUID,
        request: AnalystResultRequest,
    ): AgentResultResponse {
        val exec =
            executionRepository.findById(id).orElse(null)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        if (exec.state == ExecutionState.COMPLETED || exec.state == ExecutionState.FAILED) {
            return AgentResultResponse(documentsSaved = emptyList(), phaseStatus = exec.state.name, taskAdvanced = false)
        }
        if (exec.claimToken == null || exec.claimToken != request.claimToken) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "stale or missing claim token")
        }
        analysisPhaseOf(exec)
            ?: throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${exec.phaseKey} is not an analysis phase — report it to /api/agent/executions/{id}/result",
            )
        return externalResultProcessorService.processAnalyst(exec, request)
    }

    fun status(id: UUID): AgentExecutionStatus {
        val exec =
            executionRepository.findById(id).orElse(null)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        return AgentExecutionStatus(exec.id!!, exec.state.name, exec.attempt, exec.leaseExpiresAt)
    }

    /**
     * The Jira-attachments proxy: the agent has no Jira credentials, so cruise downloads with its
     * own (the same cached bytes the local prompt flow uses — file names carry the Jira listing
     * index as a prefix, which is the {index} in the URL). Only the claiming agent may read them.
     */
    fun attachment(
        id: UUID,
        index: Int,
    ): AttachmentFile {
        val exec =
            executionRepository.findById(id).orElse(null)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        val caller = SecurityContextHolder.getContext().authentication?.name
        if (exec.state != ExecutionState.CLAIMED || exec.claimedBy != caller) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "execution is not claimed by this agent")
        }
        // What is on disk, not what Jira would list again: the directory also holds the Figma renders the
        // context reader put there, and re-listing per image would cost a Jira round trip each time. An
        // empty directory means the sweep ran between the claim and the fetch, so it is refilled once.
        val onDisk = jiraImageStore.existing(JiraPhaseContextReader.ATTACHMENT_ROOT, exec.issueKey)
        // A task made in Cruise has no Jira issue, so its key names none to fetch files from.
        val inJira = exec.taskId?.let { taskRepository.findById(it).orElse(null) }?.inJira ?: true
        val files =
            onDisk.ifEmpty {
                if (!inJira) throw ResponseStatusException(HttpStatus.NOT_FOUND, "no attachment $index for ${exec.issueKey}")
                jiraImageStore.download(exec.issueKey, JiraPhaseContextReader.ATTACHMENT_ROOT, exec.issueKey).paths.map(::File)
            }
        val file =
            files.firstOrNull { it.name.substringBefore('-') == index.toString() }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no attachment $index for ${exec.issueKey}")
        // Opened as a regular file of the project's, through no link: the directory is in a tree sessions write in.
        val stream =
            AgentFiles.openRead(file, jiraImageStore.projectRoot())
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no attachment $index for ${exec.issueKey}")
        return AttachmentFile(file.name, stream)
    }

    /** An attachment's name and its bytes, opened ([attachment]). */
    class AttachmentFile(
        val name: String,
        val stream: InputStream,
    )

    private fun liveClaim(
        id: UUID,
        claimToken: String,
    ): PhaseExecution =
        executionRepository
            .findById(id)
            .orElse(null)
            ?.takeIf { it.state == ExecutionState.CLAIMED && it.claimToken == claimToken }
            ?: throw staleClaim()

    /** The answer to a call under a claim that is not live: another token, a run taken back or ended, or no run at all. */
    private fun staleClaim() = ResponseStatusException(HttpStatus.CONFLICT, "stale claim")
}
