package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.failRunning
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraStatusChange
import com.synder.cruise.sources.SourceSettings
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What the portal does when somebody moves a Review- or QA-phase issue to Rework in Jira.
 *
 * A status change is a decision without an explanation attached. This looks for the explanation where
 * people actually leave it — a Jira comment written around the time of the move, or review comments on
 * the open pull requests — and, having found it, takes the task back to IMPLEMENT with that text as the
 * change request. Finding nothing, it changes nothing and says on the card that whoever asked for the
 * rework has not said why: a task sent backwards on no stated grounds is a conversation between people,
 * not something to guess at.
 *
 * Two things it deliberately does not do. It leaves a task with acceptance bug sub-tasks alone — those
 * are the bug-fix flow's, which fixes them one at a time without leaving QA. And the move back to
 * IMPLEMENT is not a [FullReworkService] rework: the branch, the pull request and its approvals all
 * stay, because a reviewer asking for changes did not ask for the review to be thrown away.
 */
@Service
class ReworkTriageService(
    private val taskRepository: DeliveryTaskRepository,
    private val jiraClient: JiraClient,
    private val gitHubClient: GitHubClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val reviewCommentNoiseFilterService: ReviewCommentNoiseFilterService,
    // Reached from the jira-sync job, which DeliveryService does not know about — but the phase start
    // below goes back through DeliveryService, so the reference is lazy like every other one that closes
    // a loop through it.
    @Lazy private val deliveryService: DeliveryService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val handovers: JiraHandoverRepository,
    private val sources: SourceSettings,
) {
    companion object {
        /**
         * How long a move to Rework is left alone before it is triaged. People move the ticket first and
         * write why a moment later; triaging instantly would warn about a missing explanation that is
         * already being typed — and the warning is recorded against that move, so it would never be
         * revisited.
         */
        private val GRACE = Duration.ofMinutes(10)

        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
    }

    fun scan() {
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.REWORK_TRIAGE_ENABLED, true)) return
        val reworkStatus = deliverySettingsResolver.jiraStatus(JiraStep.REWORK) ?: return
        val tasks = taskRepository.findByPhaseIn(listOf(DeliveryPhase.REVIEW) + PhaseGroup.QA.phases)
        for (task in tasks) {
            try {
                triage(task, reworkStatus)
            } catch (e: Exception) {
                logger.warn { "rework-triage: ${task.issueKey} failed: ${e.message}" }
            }
        }
    }

    private fun triage(
        task: DeliveryTask,
        reworkStatus: String,
    ) {
        val taskId = task.id ?: return
        // The status mirrored on the task, refreshed by refreshActiveTasks earlier in this same job for
        // exactly these phases — one Jira read for the whole pass rather than one per task per loop.
        if (!task.jiraStatus
                .orEmpty()
                .trim()
                .equals(reworkStatus, ignoreCase = true)
        ) {
            // Left Rework: a warning about a move somebody has since dealt with is only noise.
            if (task.reworkWarning != null) taskWriter.update(taskId) { it.reworkWarning = null }
            return
        }
        val move = jiraClient.lastTransitionTo(task.issueKey, reworkStatus) ?: return
        if (task.reworkHandledAt == move.at) return
        if (Instant.now().isBefore(move.at.plus(GRACE))) return

        if (acceptanceBugsExist(taskId)) {
            // The bug-fix flow owns this one. Marked handled so the pass stops re-reading Jira for it.
            logger.info { "rework-triage: ${task.issueKey} has acceptance bugs — leaving it to the bug-fix flow" }
            finish(task, move, warning = null)
            return
        }

        val evidence = evidenceFor(task, move)
        if (evidence.isEmpty()) {
            finish(task, move, warning = noEvidenceWarning(move))
            logger.info { "rework-triage: ${task.issueKey} moved to $reworkStatus with nothing explaining it" }
            return
        }
        sendBackToImplement(task, move, evidence)
    }

    /** Comments around the move, from Jira and from the open pull requests, oldest first. */
    private fun evidenceFor(
        task: DeliveryTask,
        move: JiraStatusChange,
    ): List<String> {
        val window = Duration.ofMinutes(deliverySettingsResolver.getInt(DeliverySettingKeys.REWORK_EVIDENCE_WINDOW_MINUTES, 120).toLong())
        val from = move.at.minus(window)
        val to = move.at.plus(window)
        return jiraEvidence(task, from, to) + gitHubEvidence(task, from, to)
    }

    private fun jiraEvidence(
        task: DeliveryTask,
        from: Instant,
        to: Instant,
    ): List<String> =
        try {
            jiraClient
                .getComments(task.issueKey, max = sources.jira().comments.reworkTriage)
                // The portal's own comments explain nothing: it is the one that wrote them.
                .filterNot { DeliveryBotComment.isBot(it) }
                .filter { it.created != null && !it.created!!.isBefore(from) && !it.created!!.isAfter(to) }
                .map { "[Jira ${STAMP.format(it.created)}] ${it.author ?: "unknown"}: ${it.text.trim()}" }
        } catch (e: Exception) {
            logger.warn { "rework-triage: could not read Jira comments for ${task.issueKey}: ${e.message}" }
            emptyList()
        }

    private fun gitHubEvidence(
        task: DeliveryTask,
        from: Instant,
        to: Instant,
    ): List<String> {
        val org = GitHubOrgName.require(deliverySettingsResolver)
        return task.repoTargets.flatMap { target ->
            val number = PrUrls.numberOf(target.prUrl) ?: return@flatMap emptyList()
            try {
                // The portal's token, not the owner's: this runs on a scheduler thread, and reading a
                // pull request is the same fact whoever asks.
                TaskGitHubIdentityService
                    .asPortal { gitHubClient.getPrReviewComments(org, target.repo, number) }
                    .filterNot { reviewCommentNoiseFilterService.isNoise(it) }
                    .mapNotNull { c ->
                        val at = runCatching { Instant.parse(c.createdAt) }.getOrNull() ?: return@mapNotNull null
                        if (at.isBefore(from) || at.isAfter(to)) return@mapNotNull null
                        val where = c.path?.let { " ($it)" } ?: ""
                        "[${target.repo} PR #$number ${STAMP.format(at)}] ${c.user}$where: ${c.body.trim()}"
                    }
            } catch (e: Exception) {
                logger.warn { "rework-triage: could not read ${target.repo} PR comments for ${task.issueKey}: ${e.message}" }
                emptyList()
            }
        }
    }

    /**
     * Back to IMPLEMENT with the evidence as the change request, keeping everything the task already has
     * on GitHub. The review monitors go quiet first: the branch is about to take new commits, and a
     * monitor watching that pull request would answer its own comments in the middle of it — they are
     * armed again by the lifecycle when the task reaches REVIEW.
     */
    private fun sendBackToImplement(
        task: DeliveryTask,
        move: JiraStatusChange,
        evidence: List<String>,
    ) {
        val taskId = task.id!!
        val guidance =
            buildString {
                appendLine("The issue was moved to Rework in Jira by ${move.author ?: "an unknown user"} on ${STAMP.format(move.at)} UTC.")
                appendLine("Address the following, which is everything said around that moment:")
                appendLine()
                evidence.forEach { appendLine("- $it") }
            }.trim()

        // Onto the task as it is now: the pass loaded it before reading Jira and GitHub for every task in it.
        val sent =
            taskWriter.update(taskId) { fresh ->
                // Somebody dealt with it meanwhile — moved it on, or sent it back already.
                if (fresh.phase != task.phase || fresh.reworkHandledAt == move.at) return@update false
                fresh.repoTargets.forEach { it.reviewMonitorActive = false }
                // A QA hand-over of the REVIEW being left is over: nothing of it is written for a task going back.
                handovers.failRunning(taskId, "the task was sent back to IMPLEMENT by a Jira Rework")
                fresh.phase = DeliveryPhase.IMPLEMENT
                fresh.phaseStatus = PhaseStatus.PENDING
                taskLog.append(fresh, "\n--- SENT BACK TO IMPLEMENT BY A JIRA REWORK ---\n$guidance\n---\n")
                fresh.reworkHandledAt = move.at
                fresh.reworkWarning = null
                true
            } == true
        if (!sent) {
            logger.info { "rework-triage: ${task.issueKey} moved on while its rework was being read — left as it is" }
            return
        }
        // The issue follows the task: it is being worked on again, not waiting for anybody.
        try {
            val jiraMove = JIRA_MOVE.capture(task)
            taskJiraStatusService.moveTo(task, JiraStep.WORK_START)
            if (jiraMove.anyChangeIn(task)) taskWriter.update(taskId) { fresh -> jiraMove.applyChanges(task, fresh) }
        } catch (e: Exception) {
            logger.warn { "rework-triage: Jira transition failed for ${task.issueKey}: ${e.message}" }
        }
        logger.info { "rework-triage: ${task.issueKey} sent back to IMPLEMENT with ${evidence.size} item(s) of evidence" }
        try {
            deliveryService.startPhaseWithContext(taskId, guidance)
        } catch (e: Exception) {
            // The phase move is recorded either way; only the automatic start failed, and the card's own
            // Start button is what it always was.
            taskLog.append(taskId, "\nThe implement phase could not be started automatically: ${e.message}\n")
            logger.warn { "rework-triage: could not start IMPLEMENT for ${task.issueKey}: ${e.message}" }
        }
    }

    private fun noEvidenceWarning(move: JiraStatusChange): String =
        "${move.author ?: "Someone"} moved this issue to Rework on ${STAMP.format(move.at)} UTC without saying why — " +
            "no Jira comment around that time and no review comments on the pull requests. " +
            "Ask them what needs changing, then use Request Changes."

    /** Records the move as dealt with, so the next pass leaves it alone — on the task as it is now. */
    private fun finish(
        task: DeliveryTask,
        move: JiraStatusChange,
        warning: String?,
    ) {
        taskWriter.update(task.id!!) { fresh ->
            fresh.reworkHandledAt = move.at
            fresh.reworkWarning = warning
        }
    }

    private fun acceptanceBugsExist(taskId: UUID): Boolean =
        try {
            deliveryService.acceptanceBugs(taskId).isNotEmpty()
        } catch (e: Exception) {
            // Unknown rather than "none": acting as if there were no bugs could send a task backwards
            // that the bug-fix flow was about to handle, so the safe reading is "somebody else's".
            logger.warn { "rework-triage: could not read bugs for $taskId — leaving the task alone: ${e.message}" }
            true
        }
}
