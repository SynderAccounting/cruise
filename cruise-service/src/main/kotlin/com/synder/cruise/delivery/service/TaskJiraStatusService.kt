package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.jiraErrorText
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What a Jira move ([TaskJiraStatusService.moveTo]) sets on the copy it is given: the issue's status, or why it would not move.
 * A move is a round trip of seconds, made on a copy loaded before it — the lifecycle's moves
 * ([DeliveryLifecycleService.onReviewApprovedByOperator], [DeliveryLifecycleService.onTaskDone]), Start QA's, a rework's —
 * and this is what is written onto the task as it is once Jira has answered.
 */
internal val JIRA_MOVE =
    OwnedFields(
        taskFields = listOf(DeliveryTask::jiraStatus, DeliveryTask::jiraTransitionError),
        targetFields = emptyList(),
    )

/**
 * The single way the portal moves a task's Jira issue.
 *
 * Four places used to do this with their own try/catch that logged and moved on — one of them at `debug` —
 * so a workflow without the transition, or a service account without the right, left the ticket behind with
 * nothing to see in the portal. The outcome now lands on the task
 * ([DeliveryTask.jiraTransitionError]) so the card can show it, which is what replaced the manual
 * status picker.
 *
 * Mutates the task it is handed; the caller writes that through [DeliveryTaskWriter] — on the copy a change runs on,
 * or with [JIRA_MOVE] once Jira has answered.
 */
@Service
class TaskJiraStatusService(
    private val jiraClient: JiraClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    /** Tasks' links. Null only in tests that build this by hand: a task with no Jira issue of its own moves none. */
    private val taskLinks: TaskLinkRepository? = null,
) {
    /**
     * The Jira issue [task] moves: its own for a Jira task; for any other, the first Jira issue linked to it as the same
     * work; none for a task without either.
     */
    fun jiraKeyOf(task: DeliveryTask): String? {
        if (task.inJira) return task.issueKey
        val id = task.id ?: return null
        return taskLinks
            ?.findByTaskIdOrderByCreatedAtAsc(id)
            ?.firstOrNull { it.provider == LinkProvider.JIRA }
            ?.externalId
    }

    /**
     * [moveTo] the status the project named for [step]. With none named the issue stays where it is and nothing is recorded
     * on the task: a step the project gave no status is one the portal does not take, not one that failed.
     */
    fun moveTo(
        task: DeliveryTask,
        step: JiraStep,
    ): Boolean {
        val status = deliverySettingsResolver.jiraStatus(step)
        if (status == null) {
            logger.debug { "No Jira status is named for ${step.key} — ${task.issueKey} stays where it is" }
            return false
        }
        return moveTo(task, status)
    }

    /**
     * @return true when the issue is now in [targetStatus]. False when automatic transitions are off (nothing
     *   attempted), when the task has no Jira issue (a task made in Cruise: its phase is its status, nothing is
     *   attempted), or Jira refused — in the latter case the reason is recorded on the task.
     */
    fun moveTo(
        task: DeliveryTask,
        targetStatus: String,
    ): Boolean {
        val issueKey = jiraKeyOf(task) ?: return false
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)) {
            logger.debug { "Auto-Jira-transitions disabled — skipping ${task.issueKey} → $targetStatus" }
            return false
        }
        // Jira has no transition from a status to itself, so asking for one comes back as a refusal — which
        // would then be shown on the card as a problem, for the state the caller wanted in the first place.
        // The common case is a review whose approvals arrived on their own (the issue moved then) and whose
        // operator presses Approve afterwards.
        if (task.jiraStatus?.trim().equals(targetStatus.trim(), ignoreCase = true)) {
            logger.debug { "${task.issueKey} is already in '$targetStatus' — no transition needed" }
            return true
        }
        return try {
            jiraClient.transitionToStatus(issueKey, targetStatus)
            task.jiraStatus = targetStatus
            task.jiraTransitionError = null
            logger.info { "Transitioned $issueKey → $targetStatus" }
            true
        } catch (e: Exception) {
            // A timeout or a connection reset carries no message, and "Jira gave no reason" would hide the one
            // thing there is to say about it — so fall back to the exception's own name.
            val reason = e.message ?: e.javaClass.simpleName
            task.jiraTransitionError = "Jira would not move the issue to '$targetStatus': ${jiraErrorText(reason)}"
            logger.warn { "Failed to transition $issueKey → $targetStatus: $reason" }
            false
        }
    }
}
