package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.QaAutoDeployStatus
import com.synder.cruise.delivery.dto.QaStatusResponse
import com.synder.cruise.delivery.dto.QaTaskCard
import com.synder.cruise.delivery.dto.StartQaResponse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.testserver.TestServerCard
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/** Why the QA app deploys no task made in Cruise: it moves a Jira issue by key and such a task has none (use Start QA's manual mode). */
private const val NOT_A_JIRA_ISSUE = "%s has no Jira issue, and the QA app deploys Jira issues — deploy it by hand with Start QA's manual mode"

/** Start QA (manual, or an automatic deploy on a test server) and on-demand QA status. QA runs no agent sessions, so its log markers survive. */
@Service
class QaDeployService(
    private val taskRepository: DeliveryTaskRepository,
    private val testServerClient: TestServerClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    fun startQa(
        taskId: UUID,
        mode: String,
        testServerNumber: Int?,
    ): StartQaResponse {
        val task = forStart(taskId)
        // Checked before anything is written: a refused attempt leaves the phase as it was. The card computes the same
        // answer for the button (canActOnQa).
        val devTestingLabel =
            deliverySettingsResolver.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, "")
        if (!QaPhasePermission.allowed(QaPhasePermission.currentRoles(), task.jiraLabelsList(), devTestingLabel)) {
            throw AccessDeniedException(QaPhasePermission.refusal(devTestingLabel, action = "Starting QA"))
        }
        return deploy(task, mode, testServerNumber)
    }

    /**
     * An external QA agent starting the deploy itself after seeing a task nobody has deployed. Always AUTO: manual mode
     * records a handover to a person. [QaPhasePermission] does not apply (it asks whether the CALLER may act on QA; the
     * authority here is the registry, which offers this only to an agent enabled for QA), and the agent's name still
     * reaches the log and audit note through the security context.
     *
     * Refuses a task whose testing has started, which the human path allows: a person pressing Start QA twice means
     * "deploy again", an agent polling every minute would mean it by accident, and each costs a test server.
     */
    fun startQaFromAgent(
        taskId: UUID,
        testServerNumber: Int?,
    ): StartQaResponse {
        val task = forStart(taskId)
        if (task.phaseTimings.any { it.phase == DeliveryPhase.PREPARATION && it.startedAt != null }) {
            throw IllegalStateException("${task.issueKey} has already started testing — nothing to deploy")
        }
        return deploy(task, "AUTO", testServerNumber)
    }

    private fun forStart(taskId: UUID): DeliveryTask {
        val task = taskRepository.findById(taskId).orElseThrow { IllegalArgumentException("No task $taskId") }
        if (task.phase != DeliveryPhase.PREPARATION) {
            throw IllegalStateException("Start QA is only available in the Preparation phase (current: ${task.phase})")
        }
        return task
    }

    private fun deploy(
        task: DeliveryTask,
        mode: String,
        testServerNumber: Int?,
    ): StartQaResponse {
        val author = SecurityContextHolder.getContext().authentication?.name ?: "unknown"
        val warnings = mutableListOf<String>()
        val jiraMove = JIRA_MOVE.capture(task)

        val message =
            when (mode.uppercase()) {
                "MANUAL" -> {
                    AuditNote.set("${task.issueKey}: QA started manually")
                    appendLog(task, "--- QA started manually by $author ---")
                    // Only manual mode touches Jira: nothing is started on the QA app yet, so the portal records the
                    // handover. In AUTO mode the QA app owns the Jira flow.
                    transitionToQaStarted(task, warnings)
                    "QA start recorded — deploy the task manually on the QA app"
                }
                "AUTO" -> {
                    if (!testServerClient.isConfigured()) {
                        throw IllegalStateException(TestServerClient.NOT_SET_UP)
                    }
                    check(task.inJira) { NOT_A_JIRA_ISSUE.format(task.issueKey) }
                    val appResponse = testServerClient.startTesting(task.issueKey, testServerNumber)
                    val where = testServerNumber?.let { "test server #$it" } ?: "auto"
                    AuditNote.set("${task.issueKey}: QA deploy requested ($where)")
                    appendLog(
                        task,
                        "--- QA deploy requested ($where) by $author ---" + (appResponse?.let { "\nQA app response: ${it.take(500)}" } ?: ""),
                    )
                    "QA deploy requested on ${testServerNumber?.let { "test server #$it" } ?: "an auto-picked test server"}" +
                        (appResponse?.let { " — app response: ${it.take(200)}" } ?: "")
                }
                else -> throw IllegalArgumentException("Unknown Start QA mode: $mode")
            }
        // What the deploy means for the task goes onto it as it is now. An AUTO mode that throws never gets here, so a
        // failed attempt keeps the old badge and the phase unstarted, which keeps Start QA on the card.
        taskWriter.update(task.id!!) { fresh ->
            // A different build is about to be tested, so a QA agent's verdict on the previous one stops applying; while
            // it stands the agent's queue skips the task.
            if (fresh.clearQaAgentVerdict()) {
                logger.info { "${fresh.issueKey}: QA deployed again — the previous QA agent verdict no longer applies" }
            }
            // A person takes the deploy in hand in either mode, so the autopilot's attempt and its "QA deploy needs you"
            // badge stop being the story. Only autoDeployForAutopilot writes these fields, so no human data is erased.
            fresh.qaAutoDeployStatus = null
            fresh.qaAutoDeployNote = null
            // Either mode means testing has begun, so QA gets its start time.
            markQaStarted(fresh)
            jiraMove.applyChanges(task, fresh)
        }
        val server =
            when {
                mode.equals("MANUAL", ignoreCase = true) -> "a server deployed by hand"
                testServerNumber != null -> "test server #$testServerNumber"
                else -> "an auto-picked test server"
            }
        qaStarted(task, server)
        return StartQaResponse(message = message, warnings = warnings)
    }

    /**
     * The autopilot's own deploy, run when it advances a task into QA. Never throws: a refusal must be visible, not
     * break the advance, so the outcome lands on the task ([DeliveryTask.qaAutoDeployStatus]) and the task waits for a
     * human to press Start QA. Jira is left alone, as in manual AUTO mode: the QA app owns the flow from here.
     *
     * The QA app takes seconds and the approval holds no transaction, so the outcome is written onto the task as it is
     * once the app answered ([record]), never over [task], the copy loaded before the call.
     */
    fun autoDeployForAutopilot(task: DeliveryTask) {
        if (!testServerClient.isConfigured()) {
            record(task, QaAutoDeployStatus.SKIPPED, "The Test Server connection is not set up — deploy manually or set it up in Settings")
            return
        }
        if (!task.inJira) {
            record(task, QaAutoDeployStatus.SKIPPED, NOT_A_JIRA_ISSUE.format(task.issueKey))
            return
        }
        runCatching { testServerClient.startTesting(task.issueKey, null) }
            .onSuccess { response ->
                // The QA app accepted the task, so testing has begun and the phase gets its start time. SKIPPED or FAILED
                // does not stamp it: nothing is tested and the card must keep offering Start QA.
                record(
                    task,
                    QaAutoDeployStatus.REQUESTED,
                    response?.takeIf { it.isNotBlank() }?.take(500) ?: "Requested on an auto-picked test server",
                    qaStarted = true,
                )
                qaStarted(task, "an auto-picked test server")
            }.onFailure { e ->
                record(task, QaAutoDeployStatus.FAILED, e.message?.take(500) ?: e.javaClass.simpleName)
            }
    }

    /** Tells the task's people QA has begun on [server] ([EventType.QA_STARTED]). */
    private fun qaStarted(
        task: DeliveryTask,
        server: String,
    ) {
        notifierService?.notify(NotificationEvent(EventType.QA_STARTED, task, mapOf("testServer" to server)))
    }

    /**
     * Stamps the QA phase's start time, the [DeliveryTask.phaseTimings] row other phases get from [AgentSessionManager]
     * when their session starts; QA runs no session, so Start QA and the autopilot's accepted deploy stamp it.
     *
     * It is also the "QA has begun" marker the card reads to offer Start QA or Approve; `phaseStatus` cannot carry it,
     * since RUNNING means a live agent session and the idle watchdog and startup reconciler act on it.
     *
     * The FIRST start wins: pressing Start QA again must not rewrite when testing began. A full rework nulls the
     * timings it restarts, so a genuinely restarted QA stamps fresh.
     *
     * It also ends the review watch, because testing beginning is what ends a review; approving Review does not, since
     * reviewers keep commenting between the approval and the first tester and the portal should keep answering. Both
     * entrances to QA (operator's Start QA, autopilot's accepted deploy) converge here.
     */
    private fun markQaStarted(task: DeliveryTask) {
        val existing = task.phaseTimings.find { it.phase == DeliveryPhase.PREPARATION }
        if (existing == null) {
            task.phaseTimings.add(
                DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.PREPARATION, startedAt = Instant.now()),
            )
        } else if (existing.startedAt == null) {
            existing.startedAt = Instant.now()
            existing.completedAt = null
        }
        val watched = task.repoTargets.filter { it.reviewMonitorActive }
        if (watched.isNotEmpty()) {
            watched.forEach { it.reviewMonitorActive = false }
            logger.info { "${task.issueKey}: QA started — stopped watching ${watched.size} pull request(s)" }
        }
    }

    /** Writes the autopilot deploy's outcome onto the task as it is now, with QA's start ([markQaStarted]) when the QA app accepted. */
    private fun record(
        task: DeliveryTask,
        status: QaAutoDeployStatus,
        note: String,
        qaStarted: Boolean = false,
    ) {
        taskWriter.update(task.id!!) { fresh ->
            fresh.qaAutoDeployStatus = status
            fresh.qaAutoDeployNote = note
            if (qaStarted) markQaStarted(fresh)
        } ?: return
        val headline =
            when (status) {
                QaAutoDeployStatus.REQUESTED -> "--- QA auto-deploy requested by autopilot ---"
                QaAutoDeployStatus.FAILED -> "--- QA auto-deploy FAILED — press Start QA to deploy manually ---"
                QaAutoDeployStatus.SKIPPED -> "--- QA auto-deploy skipped — press Start QA to deploy manually ---"
            }
        appendLog(task, "$headline\n$note")
        logger.info { "qa-auto-deploy: ${task.issueKey} -> $status ($note)" }
    }

    /**
     * Records the handover in Jira through [TaskJiraStatusService], so a refusal lands on the card as
     * [DeliveryTask.jiraTransitionError] instead of a vanishing toast, and switched-off automatic transitions give a
     * warning rather than silence.
     */
    private fun transitionToQaStarted(
        task: DeliveryTask,
        warnings: MutableList<String>,
    ) {
        // A task made in Cruise has no issue to move.
        if (!task.inJira) return
        // A project that named no status for the start of QA leaves its issue where it is: nothing to warn about.
        val target = deliverySettingsResolver.jiraStatus(JiraStep.QA_STARTED) ?: return
        if (taskJiraStatusService.moveTo(task, target)) return
        // moveTo records the reason on the task when Jira refused and nothing when it never tried (automatic transitions
        // off), which tells the two cases apart.
        warnings +=
            task.jiraTransitionError
                ?: "Automatic Jira transitions are switched off — move ${task.issueKey} to '$target' yourself"
    }

    fun qaStatus(taskId: UUID): QaStatusResponse {
        val task = taskRepository.findById(taskId).orElseThrow { IllegalArgumentException("No task $taskId") }
        if (!testServerClient.isConfigured()) return QaStatusResponse(configured = false)
        val report = testServerClient.status()
        val allCards = report.activelyTesting + report.readyForProd + report.needsAttention + report.available
        val card = allCards.firstOrNull { it.mentions(task.issueKey) }
        return QaStatusResponse(
            configured = true,
            appUrl = testServerClient.baseUrl(),
            availableNumbers = report.available.map { it.number }.sorted(),
            queuedCount = report.queuedForTest.size,
            activelyTestingCount = report.activelyTesting.size,
            lastSyncedAt = report.lastSyncedAt,
            taskCard =
                card?.let {
                    QaTaskCard(
                        number = it.number,
                        status = it.status,
                        infraStatus = it.infraStatus,
                        deployedRepos = it.deployedRepos,
                        failedDeployments = it.failedDeployments,
                        prTitle = it.prTitle,
                    )
                },
        )
    }

    private fun TestServerCard.mentions(issueKey: String): Boolean =
        (tasks?.toString()?.contains(issueKey, ignoreCase = true) == true) ||
            (prTitle?.contains(issueKey, ignoreCase = true) == true)

    /** Puts [lines] in the task's log on lines of their own: a plain append through [TaskLog], always starting with a newline. */
    private fun appendLog(
        task: DeliveryTask,
        lines: String,
    ) = taskLog.append(task, "\n$lines\n")
}
