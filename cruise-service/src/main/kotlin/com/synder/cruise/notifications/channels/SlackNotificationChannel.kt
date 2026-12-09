package com.synder.cruise.notifications.channels

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.ChannelAvailability
import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.ChannelOption
import com.synder.cruise.notifications.ChannelOutcome
import com.synder.cruise.notifications.MentionPeople
import com.synder.cruise.notifications.MentionRole
import com.synder.cruise.notifications.NotificationChannel
import com.synder.cruise.notifications.OutgoingMessage
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.SlackMessageRef
import com.synder.cruise.notifications.SlackVia
import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * A Slack message. To the task's channel ([TaskSlackChannelsService]) when the message goes there and the project opens task
 * channels — the people it mentions invited and named in it; otherwise a direct message to each of them. People are found in
 * Slack by email. A question in the channel tells how to answer it, and its message is what a reply's thread names.
 */
@Component
class SlackNotificationChannel(
    private val slack: SlackClient,
    private val taskSlackChannelsService: TaskSlackChannelsService,
    private val people: MentionPeople,
) : NotificationChannel {
    override val id = ChannelIds.SLACK
    override val title = "Slack"
    override val description = "A direct message, or the task's channel when the project opens one."
    override val roles =
        listOf(
            MentionRole.ASKED,
            MentionRole.OWNER,
            MentionRole.ASSIGNEE,
            MentionRole.REPORTER,
            MentionRole.PRODUCT_OWNER,
            MentionRole.QA,
            MentionRole.APPROVER,
        )
    override val options =
        listOf(
            ChannelOption(
                "via",
                "To",
                listOf(
                    SlackVia.CHANNEL.name to "The task's channel",
                    SlackVia.DM.name to "A direct message",
                ),
            ),
        )
    override val connectionSection = "c-slack"

    override fun availability(): ChannelAvailability =
        if (slack.isConfigured()) ChannelAvailability(true) else ChannelAvailability(false, "Slack is not connected")

    override fun deliver(message: OutgoingMessage): List<ChannelOutcome> {
        val emails = people.emails(message.event, message.destination.mention)
        val toChannel = (message.destination.via ?: SlackVia.CHANNEL) == SlackVia.CHANNEL && message.config.slackChannel.enabled
        return if (toChannel) listOf(toTaskChannel(message, emails)) else toPeople(message, emails)
    }

    /** A direct message about [task] to [email] — the author of a task no channel reached; false when Slack knows nobody by it. */
    fun tell(
        task: DeliveryTask,
        email: String,
        text: String,
        taskUrl: String?,
    ): Boolean {
        val user = slack.userIdByEmail(email) ?: return false
        slack.sendDm(user, direct(task, text, taskUrl))
        return true
    }

    private fun toTaskChannel(
        message: OutgoingMessage,
        emails: List<String>,
    ): ChannelOutcome {
        val task = message.event.task
        return try {
            val (channel, opened) = taskSlackChannelsService.channelFor(task, message.config.slackChannel.visibility)
            val invited = if (opened) emails + people.emails(message.event, message.config.slackChannel.invite) else emails
            val missing = taskSlackChannelsService.invite(channel, invited)
            val mentions = emails.filter { it !in missing }.mapNotNull { slack.userIdByEmail(it) }.joinToString("") { "<@$it> " }
            val question = message.event.type.question
            val hint = question?.takeIf { message.config.slackChannel.answers }?.let { "\n\n${hint(it, task)}" }.orEmpty()
            val ts = slack.sendMessage(channel.channelId, mentions + message.text + hint)
            ChannelOutcome(
                channel = id,
                target = "#${channel.channelName}",
                delivered = true,
                slackMessage = if (question != null && hint.isNotEmpty()) SlackMessageRef(channel.channelId, ts) else null,
                unmentioned = unmentioned(message, emails, missing),
            )
        } catch (e: Exception) {
            logger.warn { "Slack message to ${task.issueKey}'s channel failed: ${e.message}" }
            ChannelOutcome(id, "the task's Slack channel", delivered = false, error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun toPeople(
        message: OutgoingMessage,
        emails: List<String>,
    ): List<ChannelOutcome> {
        val roles = message.destination.mention
        if (emails.isEmpty()) {
            return if (roles.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    ChannelOutcome(
                        id,
                        "Slack",
                        delivered = false,
                        error = "nobody to tell: Cruise has no email for ${roles.joinToString { it.label.lowercase() }}",
                    ),
                )
            }
        }
        val task = message.event.task
        return emails.map { email ->
            try {
                if (tell(task, email, message.text, message.fields["taskUrl"])) {
                    ChannelOutcome(id, email, delivered = true)
                } else {
                    ChannelOutcome(id, email, delivered = false, error = "Slack knows nobody by $email")
                }
            } catch (e: Exception) {
                logger.warn { "Slack message to $email about ${task.issueKey} failed: ${e.message}" }
                ChannelOutcome(id, email, delivered = false, error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun unmentioned(
        message: OutgoingMessage,
        emails: List<String>,
        missing: List<String>,
    ): List<String> {
        val roles = message.destination.mention
        val noEmail = if (roles.isNotEmpty() && emails.isEmpty()) roles.map { it.label } else emptyList()
        return noEmail + missing
    }

    private fun direct(
        task: DeliveryTask,
        text: String,
        taskUrl: String?,
    ): String = "*${task.issueKey}* — ${task.summary.orEmpty()}: $text" + taskUrl?.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()

    companion object {
        /** The last line of every question: where its answer is read, which a new message in the channel is not. */
        const val HOW_TO_ANSWER =
            "*Answer in the thread of this message (Reply in thread), in one reply. " +
                "A new message in the channel is not taken as an answer.*"

        /** A question's closing lines: what happens with the answer, then, last, how to give it. */
        fun hint(
            kind: QuestionKind,
            task: DeliveryTask,
        ): String {
            val next =
                when (kind) {
                    QuestionKind.RESEARCH ->
                        if (task.autopilot) {
                            "Research then runs again with your answer."
                        } else {
                            "Your answer goes onto the task, and its owner runs Research again with it."
                        }
                    QuestionKind.QA_CLARIFICATION -> "The QA agent then goes on with your answer."
                }
            return "_${next}_\n$HOW_TO_ANSWER"
        }
    }
}
