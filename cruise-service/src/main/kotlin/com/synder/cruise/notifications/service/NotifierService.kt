package com.synder.cruise.notifications.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.ChannelOutcome
import com.synder.cruise.notifications.MessageTemplate
import com.synder.cruise.notifications.NotificationChannels
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.NotificationMessage
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.OutgoingMessage
import com.synder.cruise.notifications.channels.SlackNotificationChannel
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The one way Cruise tells people about a task: an emitter raises an [NotificationEvent] where its moment happens, and every
 * message the project sends on it ([NotificationSettings]) goes to its channels ([NotificationChannels]) with its text and
 * mentions. A channel the project switched off or that is not connected is skipped; a refusal is a line in the task's log and
 * never fails the step that raised the event.
 */
@Service
class NotifierService(
    private val settings: NotificationSettings,
    private val channels: NotificationChannels,
    private val slack: SlackNotificationChannel,
    private val links: TaskLinkRepository,
    private val deliverySettings: DeliverySettingsResolver,
    private val portalLinks: PortalLinks,
    private val taskLog: TaskLog,
) {
    fun notify(event: NotificationEvent): NotificationResult =
        try {
            send(event)
        } catch (e: Exception) {
            logger.warn(e) { "Telling about ${event.type.id} of ${event.task.issueKey} failed: ${e.message}" }
            NotificationResult()
        }

    private fun send(event: NotificationEvent): NotificationResult {
        val config = settings.config()
        val messages = config.messagesOn(event.type, event.phase)
        if (messages.isEmpty()) return NotificationResult()
        val fields = fieldsOf(event)
        val outcomes = mutableListOf<ChannelOutcome>()
        for (message in messages) {
            val text = MessageTemplate.render(message.text, fields)
            val sent = mutableListOf<ChannelOutcome>()
            for ((channelId, destination) in message.to) {
                val channel = channels.byId(channelId) ?: continue
                if (channelId in event.skip || (!config.channelOn(channelId) && channelId !in message.fixed)) continue
                if (!channel.availability().connected) continue
                sent +=
                    try {
                        channel.deliver(OutgoingMessage(event, message.id, text, destination, config, fields))
                    } catch (e: Exception) {
                        listOf(ChannelOutcome(channelId, channel.title, delivered = false, error = e.message ?: e.javaClass.simpleName))
                    }
            }
            if (message.tellsAuthor) tellAuthor(event, text, fields, sent)?.let { sent += it }
            report(event.task, message, sent)
            outcomes += sent
        }
        return NotificationResult(outcomes)
    }

    private fun fieldsOf(event: NotificationEvent): Map<String, String> {
        val address = portalLinks.projectAddress()
        val task = event.task
        return mapOf(
            "issueKey" to task.issueKey,
            "summary" to task.summary.orEmpty(),
            "taskUrl" to portalLinks.taskUrl(address, task.issueKey).orEmpty(),
            "project" to address?.projectKey.orEmpty(),
        ) + event.fields
    }

    /**
     * A task with no tracker and no linked issue tells its author in Slack when nothing else of the message reached anybody, while
     * the project lets it (`delivery.slack-task-notices`) — where a Jira task's issue would get a comment.
     */
    private fun tellAuthor(
        event: NotificationEvent,
        text: String,
        fields: Map<String, String>,
        sent: List<ChannelOutcome>,
    ): ChannelOutcome? {
        val task = event.task
        if (task.tracker != TaskTracker.NONE || sent.any { it.delivered }) return null
        if (task.id
                ?.let { links.findByTaskIdOrderByCreatedAtAsc(it) }
                .orEmpty()
                .isNotEmpty()
        ) {
            return null
        }
        if (!deliverySettings.getBoolean(DeliverySettingKeys.SLACK_TASK_NOTICES, true) || !slack.availability().connected) return null
        val email = author(task) ?: return null
        return try {
            if (slack.tell(task, email, text, fields["taskUrl"])) ChannelOutcome(ChannelIds.SLACK, email, delivered = true) else null
        } catch (e: Exception) {
            logger.warn { "Could not tell $email about ${task.issueKey} in Slack: ${e.message}" }
            null
        }
    }

    /** The first of the task's operator, starter and assignee that is an address. */
    private fun author(task: DeliveryTask): String? =
        listOf(task.operatorEmail, task.startedBy, task.assigneeEmail).firstOrNull {
            it?.contains('@') ==
                true
        }

    /** A refusal, or a mention nobody could be found for, is a line in the task's log. */
    private fun report(
        task: DeliveryTask,
        message: NotificationMessage,
        sent: List<ChannelOutcome>,
    ) {
        val id = task.id ?: return
        val lines =
            sent.mapNotNull { outcome ->
                when {
                    !outcome.delivered && outcome.error != null -> "Could not tell ${outcome.target}: ${outcome.error}"
                    outcome.unmentioned.isNotEmpty() ->
                        "${outcome.target}: told without mentioning ${outcome.unmentioned.joinToString()} — nobody found for them"
                    else -> null
                }
            }
        if (lines.isEmpty()) return
        taskLog.append(id, lines.joinToString("") { "\n--- ${message.event.title}: $it ---\n" })
    }
}
