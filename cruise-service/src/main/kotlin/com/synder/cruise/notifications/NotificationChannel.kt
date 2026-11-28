package com.synder.cruise.notifications

/**
 * A connection Cruise can tell people through. Every bean of this type is a channel: the Notifications page lists it, every
 * message can be sent to it, and the settings name it by [id] — a new connector is one more bean and nothing else.
 */
interface NotificationChannel {
    val id: String
    val title: String

    /** What a message there is, in a sentence: "A comment on the task's Jira issue…". */
    val description: String

    /** The roles it can turn into a mention, in the order the page lists them. */
    val roles: List<MentionRole>

    val options: List<ChannelOption> get() = emptyList()

    /** The settings section of its connection, where the page sends a person to set it up. */
    val connectionSection: String

    fun availability(): ChannelAvailability

    /** Sends [message] to every target the event has in this channel. Never throws: a refusal is an outcome. */
    fun deliver(message: OutgoingMessage): List<ChannelOutcome>
}
