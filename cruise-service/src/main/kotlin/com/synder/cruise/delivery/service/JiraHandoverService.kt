package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.AgentHandoverOutcome
import com.synder.cruise.delivery.dto.JiraHandoverAnswer
import com.synder.cruise.delivery.dto.JiraHandoverForm
import com.synder.cruise.delivery.dto.JiraHandoverFormField
import com.synder.cruise.delivery.dto.JiraHandoverInfo
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.JiraApiException
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.jiraErrorText
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The QA hand-over: what approving REVIEW does before the task moves on (IMPLEMENT, for a task with no REVIEW).
 * A run reads the ticket and the final pull requests and answers in lists; the portal composes the fields from them
 * ([JiraHandoverComposer]), writes them in one request, and only then makes the move ([DeliveryService.completeJiraHandover]).
 *
 * Which fields, and whether at all, is Settings' ([JiraHandoverSettings]); a Jira without those custom fields switches the
 * step off and approval moves the task on at once. So does a task with no Jira issue to write to — neither its own nor
 * one linked to it ([TaskJiraStatusService.jiraKeyOf], the issue its status moves follow).
 *
 * A task that closes after the phase, with no QA phase to go to, is handed over to the release only: the run is asked
 * for Migration config alone, and Notes for QA says [JiraHandoverComposer.QA_SKIPPED]. With Migration config off there is
 * nothing to ask, and the fields are written at once ([asked]).
 *
 * Every attempt is a row of its own ([JiraHandover]); the task waits in its phase, RUNNING, and the database allows one
 * running attempt per task. The executor follows [PhaseExecutorPolicyService.reviewReworkExecutor]: the external agent gets a
 * QA_HANDOVER work order, anything else a read-only local session. An agent that does not take it within
 * `delivery.qa-handover-agent-wait-minutes`, lets its lease lapse or fails hands it to a local session ([runLocally]).
 *
 * An attempt that cannot finish gives the phase back WAITING_APPROVAL with the reason; what it made stays on the attempt
 * for Fill in by hand ([byHandForm]). Approving again is a new attempt.
 */
@Service
class JiraHandoverService(
    private val taskRepository: DeliveryTaskRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val settings: DeliverySettingsResolver,
    private val handoverSettings: JiraHandoverSettings,
    private val handovers: JiraHandoverRepository,
    private val jiraClient: JiraClient,
    private val jiraContextReader: JiraPhaseContextReader,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val phaseExecutor: PhaseExecutor,
    private val agentSessionManager: AgentSessionManager,
    private val gitExecutor: GitExecutor,
    private val documentReader: PhaseDocumentReader,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val mapper: ObjectMapper,
    private val executionRepository: PhaseExecutionRepository,
    // Both close a loop through this service: the monitor's autopilot starts hand-overs, DeliveryService starts and completes them.
    @Lazy private val prReviewMonitorService: PrReviewMonitorService,
    @Lazy private val deliveryService: DeliveryService,
    /** Null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** Null only in tests that build this by hand, which have QA. */
    private val qa: QaFeature? = null,
    /** Which fields hold a person's text and stay as they are; null only in tests that build this by hand: every field is written. */
    private val fieldKeeper: HandoverFieldKeeper? = null,
) {
    /** Whether the organization has QA and the step is on in Settings with at least one field to write. */
    fun isOn(): Boolean = qa?.enabled() != false && handoverSettings.fields().on

    /**
     * Whether leaving [task]'s phase hands over first: step on, task in REVIEW (or IMPLEMENT without REVIEW) heading to QA or DONE,
     * with a Jira issue to write to.
     */
    fun appliesTo(task: DeliveryTask): Boolean = refusal(task) == null

    /** Why leaving [task]'s phase does not hand over ([appliesTo]); null when it does. */
    private fun refusal(task: DeliveryTask): String? {
        val next = task.phaseAfter()
        return when {
            task.phase != handoverPhase(task) || (next != DeliveryPhase.DONE && !next.isQaPhase) ->
                "${task.issueKey} is in ${task.phase} — nothing is handed over to QA from there"
            !handoverSettings.fields().on -> SWITCHED_OFF
            qa?.enabled() == false -> "QA is switched off here — nothing is handed over"
            taskJiraStatusService.jiraKeyOf(
                task,
            ) == null -> "${task.issueKey} has no Jira issue, of its own or linked to it, to write the hand-over to"
            else -> null
        }
    }

    /** The checks every way into a hand-over makes first: the step on in Settings, and [task] handing over. Answers the Jira issue it writes to. */
    private fun requireHandingOver(
        task: DeliveryTask,
        fields: HandoverFields,
    ): String {
        check(fields.on) { SWITCHED_OFF }
        refusal(task)?.let { throw IllegalStateException(it) }
        return checkNotNull(taskJiraStatusService.jiraKeyOf(task)) { "${task.issueKey} has no Jira issue to write the hand-over to" }
    }

    /**
     * Starts the hand-over an approval asked for, by [requestedBy] (a person or "autopilot"). Answers the task as written: RUNNING,
     * unless it finished at once (no pull request to read, or nothing to ask). Throws IllegalStateException while anything runs on the task.
     */
    fun start(
        taskId: UUID,
        trigger: JiraHandoverTrigger,
        requestedBy: String,
    ): DeliveryTask {
        val task = load(taskId)
        val fields = handoverSettings.fields()
        requireHandingOver(task, fields)
        refuseWhileBusy(task)
        val qaFollows = qaFollows(task)
        val asked = asked(fields, qaFollows)
        val executor =
            withPullRequests(task)
                .takeIf { it.isNotEmpty() && asked.on }
                ?.let { phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(taskId)) }
        val by =
            when {
                !asked.on -> NOTHING_TO_ASK
                executor == null -> NOTHING_TO_READ
                executor.external -> executor.agentName?.let { "agent $it" } ?: ANY_AGENT
                else -> LOCAL
            }
        val claimed = claim(taskId, task.phase, trigger, requestedBy, by, qaFollows)
        try {
            when {
                executor == null -> complete(taskId, JiraHandoverAnswer(), by)
                executor.external -> dispatch(claimed, executor.agentName)
                else -> launchLocal(claimed, asked, qaFollows)
            }
        } catch (e: Exception) {
            logger.warn(e) { "QA hand-over of ${task.issueKey} could not start" }
            fail(taskId, "the hand-over could not start: ${e.message ?: e.javaClass.simpleName}")
        }
        return load(taskId)
    }

    /**
     * Fill in by hand: [person]'s own texts written as the hand-over's, and the task moved on. A blank text means nothing to add.
     * A task that skips QA gets [JiraHandoverComposer.QA_SKIPPED] as its Notes for QA, whatever [notes] says.
     * Jira refusing them fails the attempt (texts stay on it) and throws [JiraApiException] so the person sees Jira's words;
     * Jira taking them and the move failing throws an IllegalStateException that says so.
     */
    fun writeByHand(
        taskId: UUID,
        notes: String?,
        migration: String?,
        person: String,
    ): DeliveryTask {
        val task = load(taskId)
        val fields = handoverSettings.fields()
        requireHandingOver(task, fields)
        refuseWhileBusy(task)
        val qaFollows = qaFollows(task)
        val texts =
            JiraHandoverTexts(
                notes = notesText(fields, qaFollows) { notes?.trim()?.ifEmpty { null } ?: JiraHandoverComposer.EMPTY_NOTES },
                migration =
                    if (HandoverField.MIGRATION_CONFIG in fields) {
                        migration?.trim()?.ifEmpty { null } ?: JiraHandoverComposer.NO_MIGRATIONS
                    } else {
                        null
                    },
            )
        val by = "$person$BY_HAND"
        claim(taskId, task.phase, JiraHandoverTrigger.APPROVE, person, by, qaFollows)
        // A person's own texts: written as they are, whatever the fields hold.
        val outcome = write(load(taskId), fields, texts, by, dropped = emptyList(), keepPeoplesText = false)
        if (!outcome.jiraWritten) throw JiraApiException(outcome.error ?: "the fields were not written")
        outcome.error?.let { throw IllegalStateException(it) }
        return load(taskId)
    }

    /**
     * The texts Fill in by hand opens with: the last attempt's, if it failed on the way to Jira, else empty. Refused for a task not handing over.
     * A task that skips QA has its Notes for QA fixed ([JiraHandoverComposer.QA_SKIPPED]), shown and not editable.
     */
    fun byHandForm(taskId: UUID): JiraHandoverForm {
        val task = load(taskId)
        val fields = handoverSettings.fields()
        val issueKey = requireHandingOver(task, fields)
        val qaFollows = qaFollows(task)
        val made =
            handovers
                .findFirstByTaskIdOrderByStartedAtDesc(taskId)
                ?.takeIf { it.state == JiraHandoverState.FAILED && it.phase == task.phase }
        return JiraHandoverForm(
            fields =
                fields.ids.map { (field, jiraField) ->
                    val fixed = field == HandoverField.QA_NOTES && !qaFollows
                    JiraHandoverFormField(
                        field = field,
                        label = field.label,
                        jiraField = jiraField,
                        text =
                            when {
                                fixed -> JiraHandoverComposer.QA_SKIPPED
                                field == HandoverField.QA_NOTES -> made?.qaNotes ?: JiraHandoverComposer.EMPTY_NOTES
                                else -> made?.migrationConfig ?: JiraHandoverComposer.NO_MIGRATIONS
                            },
                        readOnly = fixed,
                    )
                },
            issueKey = issueKey,
            qaSkipped = !qaFollows,
        )
    }

    /** What Notes for QA says: null when Settings does not write it, [JiraHandoverComposer.QA_SKIPPED] when the task skips QA, else [made]. */
    private fun notesText(
        fields: HandoverFields,
        qaFollows: Boolean,
        made: () -> String,
    ): String? =
        when {
            HandoverField.QA_NOTES !in fields -> null
            qaFollows -> made()
            else -> JiraHandoverComposer.QA_SKIPPED
        }

    /**
     * What the card shows: the hand-over under way, or the last failed one while the task still waits in that phase. Null otherwise.
     * A list of cards reads them all at once ([JiraHandoverCards]).
     */
    fun cardInfo(task: DeliveryTask): JiraHandoverInfo? {
        val id = task.id ?: return null
        if (!JiraHandoverCards.mayShow(task)) return null
        return JiraHandoverCards.shown(task, handovers.findFirstByTaskIdOrderByStartedAtDesc(id)) { since ->
            executionRepository.existsByTaskIdAndKindNotAndCreatedAtAfter(id, ExecutionKind.QA_HANDOVER, since)
        }
    }

    /**
     * The answer of a local session or agent, composed into field texts and written. Null when the task is no longer handing over.
     * A task that skips QA takes Migration config from it alone: Notes for QA says [JiraHandoverComposer.QA_SKIPPED], whatever came.
     */
    fun complete(
        taskId: UUID,
        answer: JiraHandoverAnswer,
        by: String,
    ): AgentHandoverOutcome? {
        val task = load(taskId)
        val attempt = handovers.findFirstByTaskIdAndStateOrderByStartedAtDesc(taskId, JiraHandoverState.RUNNING)
        if (attempt == null || !live(task, attempt)) {
            taskLog.append(taskId, "\n[hand-over] an answer from $by came after the hand-over ended — not written\n")
            return null
        }
        val fields = handoverSettings.fields()
        val qaFollows = qaFollows(task)
        // An agent on an older brief may still send the QA lists; unasked, they are neither written nor reported as left out.
        val read = if (qaFollows) answer else answer.copy(whatToTestOnTopOfTheTicket = emptyList(), whatElseCouldBeAffected = emptyList())
        val composed = JiraHandoverComposer.compose(read, multiRepo = task.repoTargets.size > 1)
        val texts =
            JiraHandoverTexts(
                notes = notesText(fields, qaFollows) { composed.qaNotes },
                migration = composed.migration.takeIf { HandoverField.MIGRATION_CONFIG in fields },
            )
        return write(task, fields, texts, by, composed.dropped)
    }

    fun completeFromAgent(
        taskId: UUID,
        answer: JiraHandoverAnswer,
        agent: String,
    ): AgentHandoverOutcome? = complete(taskId, answer, "agent $agent")

    /**
     * Ends the running attempt of [taskId] unfinished for [reason]: the phase waits for approval, the reason goes on the card and
     * in the log. [texts] stay on the attempt for Fill in by hand; [written] says the fields are on the issue. False when none was running.
     */
    fun fail(
        taskId: UUID,
        reason: String,
        texts: JiraHandoverTexts? = null,
        by: String? = null,
        written: Boolean = false,
    ): Boolean {
        val ended =
            taskWriter.update(taskId) { fresh ->
                val attempt = handovers.lockRunning(taskId) ?: return@update false
                // Judged before the attempt ends: once failed, no attempt is anybody's live hand-over.
                val wasLive = live(fresh, attempt)
                attempt.fail(reason)
                texts?.let {
                    attempt.qaNotes = it.notes
                    attempt.migrationConfig = it.migration
                }
                by?.let { attempt.workedBy = it }
                if (wasLive) givenBack(fresh, reason, written)
                true
            } == true
        if (ended) logger.info { "QA hand-over of $taskId failed: $reason" }
        return ended
    }

    private fun givenBack(
        task: DeliveryTask,
        reason: String,
        written: Boolean,
    ) {
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL
        val title = title(qaFollows(task))
        taskLog.append(
            task,
            if (written) {
                "\n--- $title NOT FINISHED: $reason ---\n${task.issueKey} stays in ${task.phase}. " +
                    "Approve again to write the fields again and move it on, or fill them in by hand.\n"
            } else {
                "\n--- $title FAILED: $reason ---\nNothing was written to Jira, and ${task.issueKey} stays in ${task.phase}. " +
                    "Approve again to hand it over, or fill the fields in by hand.\n"
            },
        )
    }

    /**
     * Inside the move's transaction ([DeliveryService.completeJiraHandover]): ends the running attempt as written and answers it.
     * Null when there is no running attempt (a Stop came first); the attempt fails instead when the task is no longer RUNNING in its phase.
     */
    fun endAsWritten(
        task: DeliveryTask,
        texts: JiraHandoverTexts,
        by: String,
    ): JiraHandover? {
        val attempt = handovers.lockRunning(task.id!!) ?: return null
        if (!live(task, attempt)) {
            attempt.fail("the task changed while it was being handed over — the fields are on the issue, the task stays where it is")
            return null
        }
        attempt.written(
            texts.notes,
            texts.migration,
            by,
            notesKept = HandoverField.QA_NOTES in texts.kept,
            migrationKept = HandoverField.MIGRATION_CONFIG in texts.kept,
        )
        return attempt
    }

    /** Inside the card's Stop transaction: ends a running attempt. True when it was the task's own hand-over, false otherwise. */
    fun endOnStop(
        task: DeliveryTask,
        reason: String,
    ): Boolean {
        val attempt = handovers.lockRunning(task.id!!) ?: return false
        attempt.fail(reason)
        return attempt.phase == task.phase
    }

    /** The agent will not answer ([why]); a local session takes over. */
    fun runLocally(
        taskId: UUID,
        why: String,
    ) {
        val task =
            taskWriter.update(taskId) { fresh ->
                val attempt = handovers.lockRunning(taskId)?.takeIf { live(fresh, it) } ?: return@update null
                attempt.workedBy = LOCAL
                taskLog.append(fresh, "\n--- ${title(qaFollows(fresh))}: $why — a local session takes it ---\n", activity = true)
                fresh
            } ?: return
        try {
            val qaFollows = qaFollows(task)
            launchLocal(task, asked(handoverSettings.fields(), qaFollows), qaFollows)
        } catch (e: Exception) {
            logger.warn(e) { "QA hand-over of ${task.issueKey} could not start locally" }
            fail(taskId, "the hand-over could not start here either: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Watchdog: a hand-over nobody took within [agentWaitMinutes], or one whose lease lapsed, goes to a local session. It is never
     * re-queued for an agent.
     *
     * Each run is abandoned by one statement that holds only while the run is still as the sweep read it — waiting, or claimed
     * with its lease run out — and only a run it abandoned goes to a local session ([giveUp]). A claim or a heartbeat that
     * reached the run after the read leaves it the agent's: written over, the agent would have kept working while a local
     * session did the same, and its answer would have been refused.
     */
    fun sweepAgentHandovers() {
        val now = Instant.now()
        val since = now.minus(Duration.ofMinutes(agentWaitMinutes().toLong()))
        executionRepository
            .findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, ExecutionKind.QA_HANDOVER)
            .filter { it.createdAt?.isBefore(since) == true }
            .forEach { waiting ->
                giveUp(waiting, "${whoOf(waiting)} did not take it within ${agentWaitMinutes()} min", executionRepository::abandonPending)
            }
        executionRepository
            .findByStateAndWorkerIdAndLeaseExpiresAtBefore(ExecutionState.CLAIMED, EXTERNAL_WORKER_ID, now)
            .filter { it.kind == ExecutionKind.QA_HANDOVER }
            .forEach { lapsed -> giveUp(lapsed, "${whoOf(lapsed)} took it and stopped answering", executionRepository::abandonExpiredLease) }
    }

    fun agentWaitMinutes(): Int = settings.getInt(DeliverySettingKeys.QA_HANDOVER_AGENT_WAIT_MINUTES, 15).coerceAtLeast(1)

    private fun whoOf(execution: PhaseExecution): String = (execution.claimedBy ?: execution.requiredAgent)?.let { "agent $it" } ?: "no agent"

    /**
     * Abandons [execution] for [why] by [abandon] — run id, error, now — a statement that holds only while the run is as the
     * sweep read it, and hands its hand-over to a local session only when that statement abandoned it. Otherwise the run is
     * left as it is: the agent's.
     */
    private fun giveUp(
        execution: PhaseExecution,
        why: String,
        abandon: (UUID, String, Instant) -> Int,
    ) {
        val id = execution.id ?: return
        if (abandon(id, why, Instant.now()) == 0) {
            logger.info { "QA hand-over run $id of ${execution.issueKey} was taken, renewed or ended after the sweep read it — left as it is" }
            return
        }
        execution.taskId?.let { runLocally(it, why) }
    }

    /**
     * Writes [texts] into the Settings fields of the task's Jira issue — its own, or the one linked to it — in one request, then
     * lets the task move. A field with no text is skipped. The attempt is checked just before Jira is called (a Stop has the last
     * word). A move failing after Jira took the fields ends the attempt as not finished, saying the fields are on the issue, instead
     * of reaching the caller, whose handling would claim nothing was written.
     */
    private fun write(
        task: DeliveryTask,
        fields: HandoverFields,
        texts: JiraHandoverTexts,
        by: String,
        dropped: List<String>,
        keepPeoplesText: Boolean = true,
    ): AgentHandoverOutcome {
        val taskId = task.id!!
        val stillRunning =
            handovers
                .findFirstByTaskIdAndStateOrderByStartedAtDesc(
                    taskId,
                    JiraHandoverState.RUNNING,
                )?.takeIf { live(load(taskId), it) }
        if (stillRunning == null) {
            taskLog.append(taskId, "\n[hand-over] the hand-over ended before its fields were written — not written\n")
            return AgentHandoverOutcome(
                jiraWritten = false,
                jiraStatus = null,
                dropped = dropped,
                error = "the hand-over ended before it was written",
            )
        }
        // The link may have been removed while the run worked.
        val issueKey = taskJiraStatusService.jiraKeyOf(task)
        if (issueKey == null) {
            val why = "${task.issueKey} has no Jira issue to write the fields to any more"
            fail(taskId, why, texts, by)
            return AgentHandoverOutcome(jiraWritten = false, jiraStatus = null, dropped = dropped, error = why)
        }
        val decision =
            try {
                decide(taskId, issueKey, fields, texts, keepPeoplesText)
            } catch (e: Exception) {
                val why = "Jira's fields could not be read: ${jiraErrorText(e.message)}"
                fail(taskId, why, texts, by)
                return AgentHandoverOutcome(jiraWritten = false, jiraStatus = null, dropped = dropped, error = why)
            }
        val values = decision.values
        if (values.isNotEmpty()) {
            try {
                jiraClient.updateFields(issueKey, values)
            } catch (e: Exception) {
                val why = "Jira did not take the fields: ${jiraErrorText(e.message)}"
                fail(taskId, why, texts, by)
                return AgentHandoverOutcome(jiraWritten = false, jiraStatus = null, dropped = dropped, error = why)
            }
        }
        try {
            deliveryService.completeJiraHandover(taskId, texts.copy(kept = decision.kept), by, dropped, writtenTo = issueKey)
        } catch (e: Exception) {
            logger.warn(e) { "QA hand-over of ${task.issueKey}: the fields are written, and completing it failed" }
            val why = "the fields are on the Jira issue, but the task could not move on: ${e.message ?: e.javaClass.simpleName}"
            // A running attempt left means the move's transaction never committed; none left means the move went through.
            if (fail(taskId, why, texts, by, written = true)) {
                return AgentHandoverOutcome(jiraWritten = true, jiraStatus = load(taskId).jiraStatus, dropped = dropped, error = why)
            }
        }
        return AgentHandoverOutcome(jiraWritten = true, jiraStatus = load(taskId).jiraStatus, dropped = dropped)
    }

    /** What [write] writes: every field Cruise has text for, but those a person wrote, which [keepPeoplesText] leaves as they are. */
    private fun decide(
        taskId: UUID,
        issueKey: String,
        fields: HandoverFields,
        texts: JiraHandoverTexts,
        keepPeoplesText: Boolean,
    ): HandoverFieldKeeper.Decision {
        val keeper = fieldKeeper?.takeIf { keepPeoplesText }
        if (keeper != null) return keeper.decide(taskId, issueKey, fields, texts)
        val values =
            buildMap {
                fields.ids[HandoverField.QA_NOTES]?.let { id -> texts.notes?.let { put(id, JiraClient.adfDocMultiline(it)) } }
                fields.ids[HandoverField.MIGRATION_CONFIG]?.let { id -> texts.migration?.let { put(id, JiraClient.adfDocMultiline(it)) } }
            }
        return HandoverFieldKeeper.Decision(values, emptySet())
    }

    /**
     * The approval's mark, in one transaction: a running attempt and the task RUNNING in its phase with a log line; refused when anything
     * took the task meanwhile. A stale running attempt is ended first. Racing approvals meet at the unique index.
     */
    private fun claim(
        taskId: UUID,
        phase: DeliveryPhase,
        trigger: JiraHandoverTrigger,
        requestedBy: String,
        by: String,
        qaFollows: Boolean,
    ): DeliveryTask =
        try {
            taskWriter.update(taskId) { fresh ->
                check(fresh.phase == phase) { "${fresh.issueKey} moved on to ${fresh.phase} meanwhile" }
                refuseWhileBusy(fresh)
                handovers.lockRunning(taskId)?.let { stale ->
                    stale.fail("left behind — the task's phase changed while it ran")
                    handovers.saveAndFlush(stale)
                }
                handovers.saveAndFlush(JiraHandover(taskId = taskId, phase = phase, trigger = trigger, requestedBy = requestedBy, workedBy = by))
                fresh.phaseStatus = PhaseStatus.RUNNING
                val skipped = if (qaFollows) "" else "; QA skipped"
                taskLog.append(fresh, "\n--- ${title(qaFollows)} (approved by $requestedBy$skipped) — $by ---\n", activity = true)
                fresh
            } ?: throw NotFoundException("Delivery task not found: $taskId")
        } catch (e: DataIntegrityViolationException) {
            throw IllegalStateException("the task is already being handed over to QA", e)
        }

    private fun refuseWhileBusy(task: DeliveryTask) {
        val id = task.id!!
        check(task.phaseStatus != PhaseStatus.RUNNING && !agentSessionManager.isBusy(id) && !externalAgentDispatchService.hasActiveExternal(id)) {
            "Something is running on ${task.issueKey} — wait for it to finish, or stop it first"
        }
    }

    private fun live(
        task: DeliveryTask,
        attempt: JiraHandover,
    ): Boolean = attempt.state == JiraHandoverState.RUNNING && task.phase == attempt.phase && task.phaseStatus == PhaseStatus.RUNNING

    private fun dispatch(
        task: DeliveryTask,
        agentName: String?,
    ) {
        externalAgentDispatchService.dispatchHandover(task, agentName)
        taskLog.append(
            task.id!!,
            "Waiting for ${agentName?.let { "agent $it" } ?: "an agent"} to take it; " +
                "not taken within ${agentWaitMinutes()} min, a local session does.\n",
        )
    }

    /**
     * The local session: worktrees at each PR head, diffs written to files, read-only access. Asked about [fields] alone — those
     * [asked] leaves it. Its last message is the answer ([onLocalDone]).
     */
    private fun launchLocal(
        task: DeliveryTask,
        fields: HandoverFields,
        qaFollows: Boolean,
    ) {
        // A session the launch gate refuses (e.g. paused Claude subscription) fails the attempt with the gate's reason.
        val taskId = task.id!!
        agentSessionManager.checkLaunch(taskId, task.phase.name, readOnly = true)
        val reposBase = File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
        val baseBranch = BaseBranch.require(settings)
        val scratchDir = "$SCRATCH_DIR/$taskId"
        // Scratch in a tree sessions write in: emptied and made without following links (AgentFiles).
        val scratch = File(reposBase, scratchDir)
        AgentFiles.deleteTree(scratch, reposBase)
        AgentFiles.ensureDir(scratch, reposBase)
        try {
            val repos =
                taskGitHubIdentityService.onBehalfOfOwner(task) {
                    withPullRequests(task).map { target -> prepareRepo(task, target, reposBase, scratch, baseBranch) }
                }
            val jira =
                try {
                    if (task.inJira) jiraContextReader.readForScope(task.issueKey) else jiraContextReader.ownContext(task)
                } catch (e: Exception) {
                    logger.warn { "QA hand-over of ${task.issueKey}: Jira could not be read — ${e.message}" }
                    null
                }
            // The snapshot of the task's sources, when its phases read it.
            val snapshot = snapshotReadingService?.toRead(task)
            // An engine held to reading by the sandbox has a shell, and its prompt says so (Codex, Gemini).
            val readsByShell = agentSessionManager.readOnlyReadsByShell(taskId, task.phase.name)
            val prompt =
                PhasePromptBuilder.buildJiraHandoverPrompt(
                    task.issueKey,
                    task.summary.orEmpty(),
                    jira,
                    repos,
                    fields,
                    snapshot,
                    readsByShell,
                    qaFollows = qaFollows,
                )
            val answer = AtomicReference<String?>()
            val sink =
                object : SessionSink by agentSessionManager.sideSessionSink(taskId, scratchDir) {
                    override fun onResultText(text: String) = answer.set(text)
                }
            val started =
                phaseExecutor.startWithSink(
                    ExecutionSpec(
                        kind = ExecutionKind.QA_HANDOVER,
                        taskId = taskId,
                        issueKey = task.issueKey,
                        phaseKey = task.phase.name,
                        prompt = prompt,
                        workingDir = scratchDir,
                        returnStatus = PhaseStatus.WAITING_APPROVAL,
                        readOnly = true,
                        readDirs = repos.map { it.codeDir } + listOfNotNull(snapshot?.dir?.toString()),
                    ),
                    sink,
                    cleanup = { AgentFiles.deleteTree(scratch, reposBase) },
                    onDone = { _, success -> onLocalDone(taskId, success, answer.get()) },
                )
            if (!started) {
                AgentFiles.deleteTree(scratch, reposBase)
                // The gate may have closed since: its sentence is reported, not a busy slot. A busy slot is named when it still is.
                val why =
                    agentSessionManager.launchRefusal(taskId, task.phase.name, readOnly = true)
                        ?: agentSessionManager.slotRefusal()?.let {
                            "no session could start — ${it.reason}; approve again when a session slot frees up"
                        }
                        ?: "no session could start — every session slot is busy, or the task's slot is taken; approve again when a " +
                        "session slot frees up"
                fail(taskId, why)
            }
        } catch (e: Exception) {
            AgentFiles.deleteTree(scratch, reposBase)
            throw e
        }
    }

    private fun prepareRepo(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        reposBase: File,
        scratch: File,
        baseBranch: String,
    ): PhasePromptBuilder.JiraHandoverRepo {
        val codeDir = File(reposBase, prReviewMonitorService.prepareWorkspace(target.repo, target.branch))
        val diff = gitExecutor.run(codeDir, listOf("diff", "origin/$baseBranch...HEAD"))
        check(diff.ok) { "git diff failed in ${target.repo}: ${diff.output.take(300)}" }
        val diffFile = "${target.repo}.diff"
        AgentFiles.writeText(File(scratch, diffFile), reposBase, diff.output.take(MAX_DIFF_CHARS))
        return PhasePromptBuilder.JiraHandoverRepo(
            repo = target.repo,
            prNumber = PrUrls.numberOf(target.prUrl),
            baseBranch = baseBranch,
            diffFile = diffFile,
            diffTruncated = diff.output.length > MAX_DIFF_CHARS,
            codeDir = codeDir.absolutePath,
            docs = documentReader.read(task.issueKey, target.repo, target.branch, DOCS),
        )
    }

    private fun onLocalDone(
        taskId: UUID,
        success: Boolean,
        text: String?,
    ) {
        try {
            when {
                !success -> fail(taskId, "the hand-over session failed — its output is in the log above")
                text.isNullOrBlank() -> fail(taskId, "the hand-over session ended without an answer")
                else -> {
                    val answer =
                        try {
                            JiraHandoverComposer.parseAnswer(text, mapper)
                        } catch (e: IllegalArgumentException) {
                            fail(taskId, "the hand-over session's answer could not be read — ${e.message}")
                            return
                        }
                    complete(taskId, answer, LOCAL)
                }
            }
        } catch (e: Exception) {
            logger.warn(e) { "QA hand-over of $taskId could not be finished" }
            fail(taskId, "the hand-over could not be finished: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun withPullRequests(task: DeliveryTask): List<DeliveryRepoTarget> =
        task
            .targetsSorted(PrimaryRepo.orderOf(settings))
            .filter { PrUrls.numberOf(it.prUrl) != null }

    private fun load(taskId: UUID): DeliveryTask =
        taskRepository.findById(taskId).orElseThrow { NotFoundException("Delivery task not found: $taskId") }

    companion object {
        /** Who asked when no person did: the review monitor or an autopilot's Approve & Run Next. */
        const val AUTOPILOT = "autopilot"
        const val LOCAL = "local session"
        const val ANY_AGENT = "any agent"
        const val NOTHING_TO_READ = "no pull request to read"

        /** How the attempt of texts a person filled in by hand names who worked it: "x@y.com by hand". */
        const val BY_HAND = " by hand"

        /** Who works out a hand-over that asks nothing: a task that skips QA, with Migration config off in Settings. */
        const val NOTHING_TO_ASK = "nothing to work out"

        private const val SWITCHED_OFF = "the QA hand-over is switched off in Settings"

        /** Where a local hand-over's diffs are written, under the repositories' base path. */
        const val SCRATCH_DIR = ".qa-handover"

        /** The most of one PR's diff a session is given; past it, it reads the code. */
        private const val MAX_DIFF_CHARS = 400_000

        private val DOCS = listOfNotNull(PhaseDocuments.of(DeliveryPhase.IMPLEMENT), PhaseDocuments.of(DeliveryPhase.REVIEW))

        /** The phase a hand-over leaves: REVIEW, or IMPLEMENT when there is no REVIEW. */
        fun handoverPhase(task: DeliveryTask): DeliveryPhase =
            if (DeliveryPhase.REVIEW in task.phasesList()) DeliveryPhase.REVIEW else DeliveryPhase.IMPLEMENT

        /** Whether a QA phase comes after [task]'s phase; false when leaving it closes the task, with QA skipped. */
        fun qaFollows(task: DeliveryTask): Boolean = task.phaseAfter().isQaPhase

        /**
         * The fields a run is asked about: every one Settings writes when QA follows; Migration config alone when the task skips QA,
         * whose Notes for QA is then [JiraHandoverComposer.QA_SKIPPED] — none at all with Migration config off.
         */
        fun asked(
            fields: HandoverFields,
            qaFollows: Boolean,
        ): HandoverFields = if (qaFollows) fields else HandoverFields(fields.ids.filterKeys { it == HandoverField.MIGRATION_CONFIG })

        /** What the log calls the hand-over: a QA one, or a release one when the task closes with QA skipped. */
        fun title(qaFollows: Boolean): String = if (qaFollows) "QA HAND-OVER" else "RELEASE HAND-OVER"
    }
}
