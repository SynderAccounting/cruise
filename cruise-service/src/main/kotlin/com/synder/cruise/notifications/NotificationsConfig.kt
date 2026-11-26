package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryPhase

/** The project's notifications as they apply now: the built-in messages with the project's changes, its own messages, its channels. */
data class NotificationsConfig(
    val switches: Map<String, Boolean> = emptyMap(),
    val messages: List<NotificationMessage> = BuiltInMessages.ALL,
    val slackChannel: SlackChannelSettings = SlackChannelSettings(),
) {
    /** Whether the project lets Cruise write to channel [id]; one it never named is on. */
    fun channelOn(id: String): Boolean = switches[id] ?: true

    fun messagesOn(
        event: EventType,
        phase: DeliveryPhase?,
    ): List<NotificationMessage> = messages.filter { it.event == event && it.appliesTo(phase) }

    /** Whether a question sent to [to] can be answered there: on Jira, or in the task's Slack channel while it counts replies. */
    fun readsAnswers(to: Map<String, Destination>): Boolean =
        to.any { (channel, destination) ->
            channelOn(channel) &&
                when (channel) {
                    ChannelIds.JIRA -> true
                    ChannelIds.SLACK -> slackChannel.enabled && slackChannel.answers && (destination.via ?: SlackVia.CHANNEL) == SlackVia.CHANNEL
                    else -> false
                }
        }

    companion object {
        val DEFAULT = NotificationsConfig()
    }
}
