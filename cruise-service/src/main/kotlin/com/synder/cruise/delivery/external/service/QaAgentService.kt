package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaClarificationComments
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.AgentSourcesRef
import com.synder.cruise.delivery.dto.QaAgentApproveResponse
import com.synder.cruise.delivery.dto.QaAgentResultRequest
import com.synder.cruise.delivery.dto.QaAgentResultResponse
import com.synder.cruise.delivery.dto.QaAvailableTask
import com.synder.cruise.delivery.dto.QaClarificationCommentInfo
import com.synder.cruise.delivery.dto.QaClarificationInfo
import com.synder.cruise.delivery.dto.QaRepoInfo
import com.synder.cruise.delivery.dto.QaStartResponse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.CruiseBugsService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.QaApprovers
import com.synder.cruise.delivery.service.QaDeployService
import com.synder.cruise.delivery.service.RelayedQaApproval
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.service.TestServerUrl
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.Person
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.context.annotation.Lazy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * The QA phase's external half: an agent takes a task waiting for QA, deploys it when ready, tests the environment and reports.
 *
 * The phase stays human-driven. A verdict and a document are advisory by default (recorded, commented on the ticket, shown on
 * the card). Only `delivery.qa-agent-resolution-mode` = auto-approve-on-pass lets PASSED close the task; **FAILED never closes
 * or rejects anything in either mode**.
 *
 * No claim and no lease, unlike the IMPLEMENT queue: the report is single-shot and two agents testing one environment is harmless.
 */
@Service
class QaAgentService(
    private val taskRepository: DeliveryTaskRepository,
    private val settings: DeliverySettingsResolver,
    private val workspaceManager: SessionWorkspaceManager,
    private val documentStore: PhaseDocumentStore,
    private val jiraClient: JiraClient,
    private val testServerClient: TestServerClient,
    private val qaDeployService: QaDeployService,
    // Breaks the DI cycle DeliveryService -> dispatch -> API -> here; auto-approval must go through the operator's own method.
    @Lazy private val deliveryService: DeliveryService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    /** Null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** Who may be said to have approved a QA phase ([approveFor]); null only in tests. */
    private val qaApprovers: QaApprovers? = null,
    /** The bugs of tasks made in Cruise; a FAILED report files none when null (tests). */
    private val cruiseBugsService: CruiseBugsService? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
    /** Questions asked in a task's Slack channel, whose threads carry the answers. Null only in tests that build this by hand. */
    private val slackQuestions: SlackQuestionRepository? = null,
) {
    companion object {
        const val PASSED = QaVerdict.PASSED
        const val FAILED = QaVerdict.FAILED
        const val MODE_AUTO_APPROVE = "auto-approve-on-pass"
        const val MODE_ADVISORY = "advisory"
        const val DEFAULT_MAX_CLARIFICATION_ROUNDS = 3

        /** One clock row per phase of a task: a second move into the same phase at the same moment breaks it. */
        const val PHASE_CLOCK_CONSTRAINT = "uq_delivery_phase_timings_task_phase"

        /** The constraint [e] broke, as the database names it; null when none. */
        private fun violatedConstraint(e: DataIntegrityViolationException): String? =
            generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

        /**
         * Whether the QA queue offers this task. A verdict means "done with THIS phase", so hiding on the verdict alone would hide the task
         * for the rest of the group; the human Approve that moves the phase makes it visible again. A handed-over task (NEED_HUMAN)
         * is never offered again.
         */
        fun offerable(task: DeliveryTask): Boolean = task.phase.isQaPhase && task.qaHandedOverAt == null && task.qaAgentResolutionPhase != task.phase

        /** Where a report lands when the agent names no file: one document per phase, named as the Documents tab ([PhaseDocuments]) expects. */
        fun defaultDocumentFor(phase: DeliveryPhase): String = PhaseDocuments.of(phase) ?: "qa-results.md"
    }

    /**
     * Everything in a QA phase that still needs a QA agent, including tasks nobody has deployed yet. `phase` says what is next
     * (PREPARATION deploys through [startDeploy], TESTING tests, TEST_RESULT summarises); `qaStartedAt` is null until the deploy.
     * A task is left out only while it carries a verdict for its phase ([offerable]).
     */
    fun available(): List<QaAvailableTask> =
        taskRepository
            .findAll()
            .filter { offerable(it) }
            .sortedBy { it.updatedAt }
            .map { task ->
                val primary = primaryTarget(task)
                QaAvailableTask(
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    summary = task.summary ?: "",
                    phase = task.phase,
                    environment = environmentOf(task),
                    qaStartedAt = qaStartedAt(task),
                    repos = task.repoTargets.map { QaRepoInfo(it.repo, it.branch, it.prUrl) },
                    docs = primary?.let { docsOn(it, task.issueKey) }.orEmpty(),
                    clarifications = clarificationsOf(task),
                    // The snapshot the earlier phases read: QA tests against the ticket they built to.
                    sources = snapshotReadingService?.toRead(task)?.let { AgentSourcesRef.of("/api/agent/qa/${task.id}/sources", it) },
                )
            }

    /**
     * The agent deploying a task itself: the same Start QA a tester presses, automatic mode. Guards and attribution live in
     * [QaDeployService.startQaFromAgent]; the environment may still be null because the QA application picks a server asynchronously.
     * Refused before deploying when people own the task or it awaits an answer to the agent's question (the deploy would clear that
     * verdict). The same rules as [submitResult].
     */
    fun startDeploy(
        taskId: UUID,
        testServerNumber: Int?,
        agentName: String? = null,
    ): QaStartResponse {
        val current =
            taskRepository.findById(taskId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
            }
        if (current.qaHandedOverAt != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${current.issueKey} was handed over to people — nothing to deploy")
        }
        openQuestionOn(current)?.let { open ->
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${current.issueKey} is waiting for an answer to round ${open.round} — wait for it, or hand over with NEED_HUMAN",
            )
        }
        val response = qaDeployService.startQaFromAgent(taskId, testServerNumber)
        // No claim and no lease, but the card says who holds this. Written after the deploy so a refused attempt leaves no mark.
        val task =
            if (agentName != null) {
                taskWriter.update(taskId) { fresh ->
                    fresh.qaAgentName = agentName
                    fresh.qaAgentTakenAt = Instant.now()
                    fresh
                }
            } else {
                taskRepository.findById(taskId).orElse(null)
            }
        return QaStartResponse(
            started = true,
            environment = task?.let { environmentOf(it) },
            message = response.message,
            warnings = response.warnings,
        )
    }

    /**
     * A report on the task's current QA phase: files the document, records the verdict, comments on Jira, then acts on it. A test verdict
     * closes the task only under auto-approve-on-pass and only for PASSED; NEED_HUMAN calls [handOver]; NEED_CLARIFICATION calls
     * [askClarification].
     *
     * Deliberately NOT transactional: the verdict is saved first and the rest runs in its own transactions. Joined to one, a refused
     * transition would mark it rollback-only and take the verdict and document down with it. The task's collections are eager.
     */
    fun submitResult(
        taskId: UUID,
        request: QaAgentResultRequest,
    ): QaAgentResultResponse {
        val resolution = request.resolution.trim().uppercase()
        if (resolution !in QaVerdict.ALL) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "resolution must be one of ${QaVerdict.ALL.joinToString(", ")}",
            )
        }
        val question = request.question?.trim()?.takeIf { it.isNotEmpty() }
        if (resolution == QaVerdict.NEED_CLARIFICATION && question == null) {
            throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "question is required for $resolution")
        }
        val askTo =
            request.askTo
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.isNotEmpty() }
        if (askTo != null && askTo !in QaAudience.ALL) {
            throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "askTo must be one of ${QaAudience.ALL.joinToString(", ")}")
        }
        val task =
            taskRepository.findById(taskId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
            }
        if (!task.phase.isQaPhase) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} is in ${task.phase}, not a QA phase")
        }
        // Reports the queue would never have offered. A retried timed-out NEED_HUMAN lands here, and "already done" is right for it.
        if (task.qaHandedOverAt != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} was handed over to people — nothing more to report")
        }
        // While a question is open on THIS phase the agent waits ([offerable]); NEED_HUMAN stays allowed as the way out. A person moving
        // the phase on moves past the question.
        val open = openQuestionOn(task)
        if (open != null && resolution != QaVerdict.NEED_HUMAN) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} is waiting for an answer to round ${open.round} — wait for it, or hand over with NEED_HUMAN",
            )
        }
        // No TEST verdict on something nobody deployed: [qaStartedAt] is the proof, unless the phase list skips PREPARATION. A hand-over or
        // a question needs no deploy.
        val deploySkipped = DeliveryPhase.PREPARATION !in task.phasesList()
        if (QaVerdict.isTestVerdict(resolution) && !deploySkipped && qaStartedAt(task) == null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} has not been deployed yet")
        }

        // A FAILED report on a task made in Cruise files its findings as the task's bugs; a Jira task's bugs are filed in Jira. A retried
        // report finds its FAILED already and files nothing again; a new deploy clears the verdict.
        val failedHereAlready = task.qaAgentResolution == QaVerdict.FAILED && task.qaAgentResolutionPhase == task.phase
        if (resolution == QaVerdict.FAILED && !task.inJira && request.bugs.isNotEmpty() && !failedHereAlready) {
            cruiseBugsService?.reportFromAgent(task, request.bugs, task.qaAgentName)
        }
        return when (resolution) {
            QaVerdict.NEED_HUMAN ->
                handOver(
                    task,
                    request,
                    jiraNote = "QA agent handed over to people${request.summary?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}",
                )
            QaVerdict.NEED_CLARIFICATION -> askClarification(task, request, question!!, askTo)
            else -> recordTestVerdict(task, request, resolution)
        }
    }

    /**
     * A QA person's Approve of the QA phase [task] is in, relayed by [agent] under its own token and crediting [approvedBy].
     * [AgentApiService.qaApprove] checked the registry and the phase; here the task must be waiting for exactly that approval (not
     * handed over, not in a side session, deployed for Preparation) and [approvedBy] must be able to press it themselves
     * ([QaApprovers]): 422 otherwise, nothing moved. The approval is the card's own ([DeliveryService.approveQaRelayed]) whatever
     * the resolution mode says. Losing a race with the card's Approve is a 409.
     */
    fun approveFor(
        task: DeliveryTask,
        approvedBy: String,
        agent: String,
    ): QaAgentApproveResponse {
        if (task.qaHandedOverAt != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} was handed over to people — they approve it on the card")
        }
        if (task.phaseStatus != PhaseStatus.WAITING_APPROVAL) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} is ${task.phaseStatus} in ${task.phase}, not waiting for approval",
            )
        }
        if (task.phase == DeliveryPhase.PREPARATION && qaStartedAt(task) == null) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey} has not been deployed yet — Preparation is approved once its environment is up",
            )
        }
        val approvers = checkNotNull(qaApprovers) { "no approver check is wired here" }
        val approver =
            when (val check = approvers.check(approvedBy, task)) {
                is QaApprovers.Check.Allowed -> check.approver
                is QaApprovers.Check.Refused -> throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, check.reason)
            }
        val moved =
            try {
                deliveryService.approveQaRelayed(task.id!!, RelayedQaApproval(approver, agent))
            } catch (e: DataIntegrityViolationException) {
                // A concurrent card Approve and this relay both moved the task and broke the one clock row a phase has; the phase is approved by the other.
                if (violatedConstraint(e) != PHASE_CLOCK_CONSTRAINT) throw e
                throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey}: the phase was approved at the same moment", e)
            }
        logger.info { "qa-agent: ${task.issueKey} ${task.phase} approved by ${approver.email} through $agent — now ${moved.phase}" }
        return QaAgentApproveResponse(
            approved = task.phase,
            phase = moved.phase,
            taskClosed = moved.phase == DeliveryPhase.DONE,
            approvedBy = approver.email,
        )
    }

    /** The question that still holds the task: unanswered, with the verdict still NEED_CLARIFICATION on the task's phase. */
    private fun openQuestionOn(task: DeliveryTask): QaClarification? =
        task.openClarification()?.takeIf {
            task.qaAgentResolution == QaVerdict.NEED_CLARIFICATION && task.qaAgentResolutionPhase == task.phase
        }

    /** PASSED / FAILED: closes the task only under auto-approve-on-pass and only for PASSED. */
    private fun recordTestVerdict(
        task: DeliveryTask,
        request: QaAgentResultRequest,
        resolution: String,
    ): QaAgentResultResponse {
        val saved = request.document?.let { publishDocument(task, it.filename, it.content) } ?: false
        val phase = task.phase
        appendLog(task, report(request, resolution, saved))
        notifierService?.notify(
            NotificationEvent(EventType.QA_VERDICT, task, mapOf("verdict" to resolution, "note" to request.summary?.let { " — $it" }.orEmpty())),
        )
        // The verdict goes onto the task as it is now, about the phase it reports on.
        taskWriter.update(task.id!!) { fresh -> stampVerdict(fresh, resolution, phase) }

        val mode = resolutionMode()
        // FAILED is never acted on, whatever the mode says.
        val closes = resolution == QaVerdict.PASSED && mode.equals(MODE_AUTO_APPROVE, ignoreCase = true)
        var closed = false
        if (closes) {
            try {
                deliveryService.approveQaOnAgentPass(task.id!!)
                closed = true
                logger.info { "qa-agent: ${task.issueKey} closed on a PASSED verdict ($mode)" }
            } catch (e: Exception) {
                // The verdict and document are the valuable part; a refused transition lands on the card instead of failing the report.
                val detail = "The QA agent passed ${task.issueKey}, but closing it failed: ${e.message}"
                appendLog(task, "\n--- QA AUTO-APPROVAL FAILED ---\n$detail\n---\n")
                logger.warn { "qa-agent: $detail" }
            }
        }
        return QaAgentResultResponse(resolution = resolution, documentSaved = saved, taskClosed = closed, mode = mode)
    }

    /**
     * NEED_HUMAN: the task is people's from here. The verdict is saved first; TEST_RESULT leaves the phase list and a task in PREPARATION
     * advances to TESTING through the operator's own advance, only when a Testing phase exists (otherwise advancing would reach DONE
     * and close the issue). The Jira work runs on plain values, then the task is re-loaded before writing results, since the advance
     * ran on its own instance and clears the log. Jira-side work is best-effort and lands in the task log, never the response.
     * [jiraNote] is the issue comment; [extraLog] goes into the task log.
     */
    private fun handOver(
        task: DeliveryTask,
        request: QaAgentResultRequest,
        jiraNote: String,
        extraLog: String? = null,
    ): QaAgentResultResponse {
        val saved = request.document?.let { publishDocument(task, it.filename, it.content) } ?: false
        val phaseAtReport = task.phase
        // The document took seconds: the hand-over goes onto the task as it is now.
        val handedOver =
            taskWriter.update(task.id!!) { fresh ->
                stampVerdict(fresh, QaVerdict.NEED_HUMAN, phaseAtReport)
                fresh.qaHandedOverAt = Instant.now()
                fresh.dropPhase(DeliveryPhase.TEST_RESULT)
                fresh
            } ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} disappeared while being handed over")

        var advanceError: String? = null
        var stayedForNoTesting = false
        if (phaseAtReport == DeliveryPhase.PREPARATION) {
            if (DeliveryPhase.TESTING in handedOver.phasesList()) {
                try {
                    deliveryService.advanceOnQaHandover(task.id!!)
                } catch (e: Exception) {
                    advanceError = e.message ?: e.toString()
                    logger.warn { "qa-agent: ${task.issueKey} was handed over but could not move to TESTING: $advanceError" }
                }
            } else {
                stayedForNoTesting = true
            }
        }

        // Jira work on plain values; a task made in Cruise has no issue and no QA field.
        val testerRead =
            if (!task.inJira) {
                Result.success(null)
            } else {
                readTesters(task)
            }
        val testerError = testerRead.exceptionOrNull()?.let { it.message ?: it.toString() }
        testerError?.let { logger.warn { "qa-agent: could not read the QA field of ${task.issueKey}: $it" } }
        val labelRemoval = removeSyncLabel(task)
        val note = jiraNote.trimEnd().trimEnd('.')
        // A project that named no closing status has no moment to promise.
        val closes = doneStatus()?.let { "; the task closes when the issue reaches $it" }.orEmpty()
        val commentError =
            notifierService
                ?.notify(
                    NotificationEvent(EventType.QA_HANDED_OVER, task, mapOf("reason" to note, "closes" to closes)),
                )?.failure

        val log =
            buildString {
                append(report(request, QaVerdict.NEED_HUMAN, saved, extra = extraLog))
                if (advanceError != null) {
                    append(
                        "\n--- HAND-OVER DID NOT MOVE THE TASK ---\n$advanceError\nIt is people's now either way; approve it onward by hand.\n---\n",
                    )
                }
                if (stayedForNoTesting) append("No Testing phase on this task — it stays in Preparation until Jira says it is done.\n")
                testerError?.let { append("Could not read the QA field: $it\n") }
                labelRemoval?.error?.let { append("Could not remove the Jira label ${labelRemoval.label}: $it\n") }
                commentError?.let { append("Could not tell the task's people: $it\n") }
            }
        taskWriter.update(task.id!!) { fresh ->
            appendLog(fresh, log)
            if (testerRead.isSuccess) fresh.qaTester = testerRead.getOrNull()
            if (labelRemoval?.removed == true) {
                fresh.jiraLabels =
                    fresh
                        .jiraLabelsList()
                        .filter { it != labelRemoval.label }
                        .joinToString(",")
                        .ifBlank { null }
            }
        } ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} disappeared while being handed over")
        logger.info { "qa-agent: ${task.issueKey} handed over to people on $phaseAtReport" }
        return QaAgentResultResponse(
            resolution = QaVerdict.NEED_HUMAN,
            documentSaved = saved,
            taskClosed = false,
            mode = resolutionMode(),
            handedOver = true,
        )
    }

    /** The names in the issue's QA field, comma-separated; null when nobody. */
    private fun readTesters(task: DeliveryTask): Result<String?> =
        runCatching {
            jiraClient
                .getIssue(task.issueKey)
                .qaUsers
                .joinToString(",")
                .ifBlank { null }
        }

    /** What happened to the sync label in Jira; the mirror follows only a removal that happened. */
    private data class LabelRemoval(
        val label: String,
        val removed: Boolean,
        val error: String?,
    )

    /** Removes the configured sync label in Jira (a pure Jira step; the caller updates the mirror only if it was removed). Null when nothing to remove. */
    private fun removeSyncLabel(task: DeliveryTask): LabelRemoval? {
        if (!task.inJira) return null
        val label = settings.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "").trim()
        if (label.isEmpty() || label !in task.jiraLabelsList()) return null
        return try {
            jiraClient.removeLabel(task.issueKey, label)
            LabelRemoval(label, removed = true, error = null)
        } catch (e: Exception) {
            logger.warn { "qa-agent: could not remove the label $label from ${task.issueKey}: ${e.message}" }
            LabelRemoval(label, removed = false, error = e.message ?: e.toString())
        }
    }

    /**
     * Whom the question mentions. Mentor is the issue's assignee; Jira has no product-owner field, so a PO question mentions the reporter.
     * Either falls back to the reporter; nobody when the issue could not be read.
     */
    private fun resolveMention(
        audience: String,
        issue: JiraIssue?,
    ): String? {
        if (issue == null) return null
        if (audience == QaAudience.PO) return issue.reporterAccountId
        return issue.assigneeAccountId ?: issue.reporterAccountId
    }

    private fun audienceLabel(audience: String): String = if (audience == QaAudience.PO) "the PO" else "the mentor"

    /**
     * NEED_CLARIFICATION: the agent cannot go on until someone answers [question]. A round is recorded and the question posted on the
     * issue mentioning whom [askTo] names (mentor by default, else the configured product owner for PO); the verdict hides the task
     * from the queue. The Jira sync records the first newer human comment on the round and clears the verdict; the portal reads
     * nothing into the answer. Past `delivery.qa-clarification-max-rounds` the question becomes a hand-over.
     */
    private fun askClarification(
        task: DeliveryTask,
        request: QaAgentResultRequest,
        question: String,
        askTo: String?,
    ): QaAgentResultResponse {
        val maxRounds = settings.getInt(DeliverySettingKeys.QA_CLARIFICATION_MAX_ROUNDS, DEFAULT_MAX_CLARIFICATION_ROUNDS)
        val round = task.nextClarificationRound()
        if (round > maxRounds) {
            return handOver(
                task,
                request,
                jiraNote = "QA agent handed over to people after $maxRounds clarification rounds. Last question: $question",
                extraLog = "Question (round $round, over the limit of $maxRounds): $question",
            )
        }

        val saved = request.document?.let { publishDocument(task, it.filename, it.content) } ?: false
        val phase = task.phase
        val askedAt = Instant.now()

        // Jira and Slack first, on plain values: the round-trips take seconds and the task is re-loaded after them.
        var mentionError: String? = null
        val issue =
            if (!task.inJira) {
                null
            } else {
                try {
                    jiraClient.getIssue(task.issueKey)
                } catch (e: Exception) {
                    mentionError = e.message ?: e.toString()
                    logger.warn { "qa-agent: could not read ${task.issueKey} for the mention: $mentionError" }
                    null
                }
            }
        val audience = askTo ?: QaAudience.MENTOR
        val mention = resolveMention(audience, issue)
        val asked =
            notifierService?.notify(
                NotificationEvent(
                    EventType.QA_QUESTION,
                    task,
                    mapOf("audience" to audienceLabel(audience), "round" to "$round", "maxRounds" to "$maxRounds", "question" to question),
                    asked = Person(jiraAccountId = mention, email = task.assigneeEmail.takeIf { audience == QaAudience.MENTOR }),
                ),
            )
        // Only the task's own issue is read for an answer (the Jira sync), and the task's Slack channel (a reply in the thread).
        val posted = asked?.jiraComment?.takeIf { task.inJira }
        val slack = asked?.slackMessage
        // A task made in Cruise that could not be asked in Slack has nowhere an answer is read: it goes to people as a hand-over does.
        if (!task.inJira && slack == null) {
            return handOver(
                task,
                request,
                jiraNote = "QA agent needs an answer: $question",
                extraLog = "Question for ${audienceLabel(audience)}: $question\nThis task has no Jira issue to ask on: it is handed over to people.",
            )
        }

        val extra =
            buildString {
                append("Question for ${audienceLabel(audience)} (round $round/$maxRounds): $question")
                mentionError?.let { append(" (nobody could be mentioned: $it)") }
                if (posted == null && slack == null) {
                    append("\nThe question could not be posted — tell the team; the agent is waiting for an answer on the issue.")
                }
            }
        try {
            taskWriter.update(task.id!!) { fresh ->
                // The Jira calls took seconds: stamping the question now would undo a concurrent approval or hand-over.
                if (fresh.phase != phase || fresh.qaHandedOverAt != null) {
                    logger.warn {
                        "qa-agent: ${fresh.issueKey} moved on while its round $round question was being posted; " +
                            "its Jira comment ${posted?.id ?: "(not posted)"} is left without a round"
                    }
                    throw ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "${fresh.issueKey} moved on while the question was being posted — poll the queue again",
                    )
                }
                fresh.qaClarifications.add(
                    QaClarification(
                        taskId = fresh.id!!,
                        phase = phase,
                        round = round,
                        question = question,
                        askedAt = askedAt,
                        questionCommentId = posted?.id,
                        questionPostedAt = posted?.created,
                    ),
                )
                stampVerdict(fresh, QaVerdict.NEED_CLARIFICATION)
            } ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} disappeared while its question was being asked")
        } catch (e: DataIntegrityViolationException) {
            // Two reports computed the same round; the (task_id, round_no) constraint kept one. This one's Jira comment is posted already.
            logger.warn {
                "qa-agent: ${task.issueKey} round $round lost a race with another question; " +
                    "its Jira comment ${posted?.id ?: "(not posted)"} is a duplicate: ${e.message}"
            }
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${task.issueKey}: another question was recorded at the same time — poll the queue again",
            )
        }
        // After the write: a round that lost the race above was never asked. A question in Slack is answered in its thread.
        if (slack != null) {
            taskRepository.findById(task.id!!).orElse(null)?.qaClarifications?.find { it.round == round }?.id?.let { clarification ->
                slackQuestions?.save(SlackQuestion(task.id!!, QuestionKind.QA_CLARIFICATION, clarification, slack.channelId, slack.ts))
            }
        }
        appendLog(task, report(request, QaVerdict.NEED_CLARIFICATION, saved, extra = extra))
        logger.info { "qa-agent: ${task.issueKey} asked round $round/$maxRounds on $phase (posted=${posted != null})" }
        return QaAgentResultResponse(
            resolution = QaVerdict.NEED_CLARIFICATION,
            documentSaved = saved,
            taskClosed = false,
            mode = resolutionMode(),
            questionPosted = posted != null || slack != null,
            clarificationRound = round,
        )
    }

    private fun clarificationsOf(task: DeliveryTask): List<QaClarificationInfo> =
        task.qaClarifications.sortedBy { it.round }.map { c ->
            QaClarificationInfo(
                round = c.round,
                phase = c.phase,
                question = c.question,
                askedAt = c.askedAt,
                questionPosted = c.questionCommentId != null,
                answeredAt = c.answeredAt,
                answeredBy = c.answeredBy,
                comments = QaClarificationComments.decode(c.answerComments).map { QaClarificationCommentInfo(it.author, it.created, it.text) },
            )
        }

    private fun resolutionMode(): String = settings.getString(DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE, MODE_ADVISORY).trim()

    /** The Jira status that closes a handed-over task, as the project named it. */
    private fun doneStatus(): String? = settings.jiraStatus(JiraStep.DONE)

    /**
     * When the QA work started: PREPARATION's own clock first, then the clocks of later phases, because a task past Preparation was
     * deployed even when no PREPARATION row exists (in-flight tasks' old QA clock became TESTING's). Reading PREPARATION alone would
     * call them undeployed with no way to clear it.
     */
    private fun qaStartedAt(task: DeliveryTask): Instant? =
        PhaseGroup.QA.phases.firstNotNullOfOrNull { phase -> task.phaseTimings.find { it.phase == phase }?.startedAt }

    /** Where the agent points its tests: the issue's own test server, else the QA application. Null when neither is known, not guessed. */
    private fun environmentOf(task: DeliveryTask): String? =
        TestServerUrl.from(task.testServer, settings)
            ?: runCatching { if (testServerClient.isConfigured()) testServerClient.baseUrl() else null }.getOrNull()

    private fun primaryTarget(task: DeliveryTask): DeliveryRepoTarget? {
        val primary = PrimaryRepo.orderOf(settings)
        return task.repoTargets.find { it.repo.equals(primary, ignoreCase = true) } ?: task.repoTargets.firstOrNull()
    }

    /**
     * What the earlier phases wrote, per document, from the first place that has it: the store (including the portal's own copy), then
     * `docs/{issueKey}` in the IMPLEMENT worktree, then a store Settings no longer selects. Empty is fine; a poll must not fail on it.
     */
    private fun docsOn(
        target: DeliveryRepoTarget,
        issueKey: String,
    ): Map<String, String> {
        val docs = sortedMapOf<String, String>()
        readInto(docs, documentStore, issueKey, target.repo)
        val workingCopy = workspaceManager.sessionDir(target.repo, target.branch)
        val docsDir = File(workingCopy, "docs/$issueKey")
        AgentFiles
            .list(docsDir, workingCopy)
            .filter { it.name.endsWith(".md") }
            .forEach { file -> AgentFiles.readText(file, workingCopy)?.let { docs.putIfAbsent(file.name, it) } }
        documentStore.retired()?.let { readInto(docs, it, issueKey, target.repo) }
        return docs
    }

    private fun readInto(
        docs: MutableMap<String, String>,
        store: PhaseDocumentStore,
        issueKey: String,
        repo: String,
    ) {
        try {
            store.list(issueKey, repo).filterNot { it in docs }.forEach { name -> store.read(issueKey, repo, name)?.let { docs[name] = it } }
        } catch (e: Exception) {
            logger.warn { "qa-agent: could not read the stored documents of $issueKey ($repo): ${e.message}" }
        }
    }

    /**
     * Files the report under the primary repository's name in the selected stores, or the portal's own copy ([PhaseDocumentStore.saveOwnCopy])
     * when none is selected. No worktree needed, so DONE does not take it away. Never throws; the response's `documentSaved` says what happened.
     */
    private fun publishDocument(
        task: DeliveryTask,
        filename: String?,
        content: String,
    ): Boolean {
        val target = primaryTarget(task) ?: return false
        val safeName =
            filename?.trim()?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
                ?: defaultDocumentFor(task.phase)
        return try {
            documentStore.saveOwnCopy(task.issueKey, target.repo, safeName, content)
            logger.info { "qa-agent: kept $safeName for ${task.issueKey} (${target.repo})" }
            true
        } catch (e: Exception) {
            logger.warn { "qa-agent: could not file the QA document for ${task.issueKey}: ${e.message}" }
            false
        }
    }

    private fun report(
        request: QaAgentResultRequest,
        resolution: String,
        saved: Boolean,
        extra: String? = null,
    ): String =
        buildString {
            append("\n--- QA AGENT: $resolution ---\n")
            request.summary?.takeIf { it.isNotBlank() }?.let { append("$it\n") }
            request.environment?.takeIf { it.isNotBlank() }?.let { append("Environment: $it\n") }
            if (request.checks.isNotEmpty()) {
                request.checks.forEach { check ->
                    append("- [${check.status}] ${check.name}${check.details?.let { ": $it" } ?: ""}\n")
                }
            }
            if (request.artifactUrls.isNotEmpty()) append("Artifacts: ${request.artifactUrls.joinToString(", ")}\n")
            if (!saved && request.document != null) {
                append("The report document could not be filed — see the server log.\n")
            }
            extra?.let { append("$it\n") }
            append("---\n")
        }

    /** Records [verdict] as the agent's word on [phase] (default: the current one); this is what hides the task from the queue. */
    private fun stampVerdict(
        task: DeliveryTask,
        verdict: String,
        phase: DeliveryPhase = task.phase,
    ) {
        task.qaAgentResolution = verdict
        task.qaAgentResolutionAt = Instant.now()
        task.qaAgentResolutionPhase = phase
    }

    private fun appendLog(
        task: DeliveryTask,
        text: String,
    ) = taskLog.append(task, text)
}
