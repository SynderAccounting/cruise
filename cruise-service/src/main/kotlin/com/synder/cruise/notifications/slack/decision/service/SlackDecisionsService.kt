package com.synder.cruise.notifications.slack.decision.service

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.slack.decision.DecisionModal
import com.synder.cruise.notifications.slack.repository.TaskKeyRepository
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.notifications.slack.status.SlackStatusMessage
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * "Post decision to Jira" on a task's pinned status: the button opens the form ([DecisionModal]) for a member of the task's
 * project — anybody else is told why not, in a message only they see — and the form, sent, has its decision posted
 * ([DecisionPosterService]). Who sent it is checked again: the form may outlive a membership.
 */
@Service
class SlackDecisionsService(
    private val targets: TaskKeyRepository,
    private val tasks: DeliveryTaskRepository,
    private val tenancy: Tenancy,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val slack: SlackClient,
    private val decisionPosterService: DecisionPosterService,
) {
    /** Whether [payload], a `block_actions` Slack sent, is the decision button. */
    fun isButton(payload: JsonNode): Boolean = payload["actions"]?.any { it["action_id"]?.asText() == SlackStatusMessage.DECISION_ACTION } == true

    /** The decision button pressed: its form opened for a member of the task's project, a word to anybody else. */
    fun open(
        orgId: UUID,
        payload: JsonNode,
    ) {
        val action = payload["actions"]?.firstOrNull { it["action_id"]?.asText() == SlackStatusMessage.DECISION_ACTION } ?: return
        val taskId = runCatching { UUID.fromString(action["value"]?.asText()) }.getOrNull() ?: return
        val user = payload["user"]?.get("id")?.asText() ?: return
        val channel = payload["channel"]?.get("id")?.asText() ?: payload["container"]?.get("channel_id")?.asText() ?: return
        val trigger = payload["trigger_id"]?.asText() ?: return
        val target = targets.findTargetById(orgId, taskId) ?: return
        val issueKey = asMember(target, user) { it }
        if (issueKey == null) {
            runCatching {
                slack.sendEphemeral(
                    channel,
                    user,
                    NOT_A_MEMBER,
                )
            }.onFailure { logger.warn { "Slack: could not say why not: ${it.message}" } }
            return
        }
        runCatching { slack.openModal(trigger, DecisionModal.view(taskId, issueKey, channel)) }
            .onFailure { logger.warn { "Slack: the decision form of $issueKey could not be opened: ${it.message}" } }
    }

    /** The form sent: Slack's word for a form to keep open (an empty decision) — or null, the decision on its way to Jira. */
    fun submit(
        orgId: UUID,
        payload: JsonNode,
    ): Map<String, Any>? {
        val view = payload["view"] ?: return null
        val (taskId, channel) = DecisionModal.taskAndChannel(view["private_metadata"]?.asText()) ?: return null
        val user = payload["user"]?.get("id")?.asText() ?: return null
        val decision =
            view["state"]
                ?.get("values")
                ?.get(DecisionModal.BLOCK)
                ?.get(DecisionModal.ACTION)
                ?.get("value")
                ?.asText()
                ?.trim()
                .orEmpty()
        if (decision.isEmpty()) return mapOf("response_action" to "errors", "errors" to mapOf(DecisionModal.BLOCK to "Write the decision first."))
        val target = targets.findTargetById(orgId, taskId) ?: return null
        val email = slack.lookupEmail(user)
        if (asMember(target, user, email) { it } == null) {
            return mapOf("response_action" to "errors", "errors" to mapOf(DecisionModal.BLOCK to NOT_A_MEMBER))
        }
        decisionPosterService.post(target, channel, user, email ?: slack.userName(user) ?: user, decision.take(DecisionModal.MAX_LENGTH))
        return null
    }

    /** [work] on the key of [target]'s task when Slack's [user] is a member of its project; null when not, or when it is gone. */
    private fun <T> asMember(
        target: TaskTarget,
        user: String,
        email: String? = slack.lookupEmail(user),
        work: (String) -> T,
    ): T? {
        email ?: return null
        val tenant = tenancy.tenantOf(target.projectId) ?: return null
        return TenantContext.run(tenant) {
            tasks
                .findById(target.taskId)
                .orElse(null)
                ?.takeIf { taskGitHubIdentityService.worksIn(email, it) }
                ?.let { work(it.issueKey) }
        }
    }

    companion object {
        const val NOT_A_MEMBER = "Only a member of the task's project in Cruise can post its decision to Jira."
    }
}
