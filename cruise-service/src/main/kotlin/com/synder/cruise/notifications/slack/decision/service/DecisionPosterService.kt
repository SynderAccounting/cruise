package com.synder.cruise.notifications.slack.decision.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A decision agreed in a task's Slack channel, posted to its Jira issue as Cruise's comment signed with who posted it — off the
 * request, as Slack closes the form at once. The task's log keeps it, and the channel hears it was posted, or the person who
 * posted it why it was not.
 */
@Service
class DecisionPosterService(
    private val tenancy: Tenancy,
    private val tasks: DeliveryTaskRepository,
    private val jira: JiraClient,
    private val slack: SlackClient,
    private val taskLog: TaskLog,
) {
    @Async
    fun post(
        target: TaskTarget,
        channel: String,
        user: String,
        who: String,
        decision: String,
    ) {
        val tenant = tenancy.tenantOf(target.projectId) ?: return
        TenantContext.run(tenant) {
            val task = tasks.findById(target.taskId).orElse(null) ?: return@run
            try {
                jira.addMultilineCommentWithMentions(
                    task.issueKey,
                    "${DeliveryBotComment.MARKER}: Decision agreed in Slack, posted by $who:\n$decision",
                    emptyList(),
                )
            } catch (e: Exception) {
                logger.warn { "${task.issueKey}: the decision from Slack could not be posted to Jira: ${e.message}" }
                taskLog.append(task, "\n--- DECISION from Slack by $who could not be posted to Jira: ${e.message} ---\n")
                runCatching { slack.sendEphemeral(channel, user, "The decision could not be posted to ${task.issueKey} in Jira: ${e.message}") }
                return@run
            }
            taskLog.append(task, "\n--- DECISION posted to Jira from Slack by $who ---\n$decision\n")
            val quoted = decision.lines().joinToString("\n") { "> $it" }
            runCatching { slack.sendMessage(channel, "Decision on ${task.issueKey} posted to Jira by $who:\n$quoted") }
                .onFailure { logger.warn { "${task.issueKey}: the channel could not be told of the decision: ${it.message}" } }
        }
    }
}
