package com.synder.cruise.notifications

/** The task's Slack channel, as the project sets it up. */
data class SlackChannelSettings(
    /** Whether Slack messages sent to the channel open one for the task; off, they go as direct messages. */
    val enabled: Boolean = false,
    /** Who is invited when the channel opens, besides everyone a message asks for an answer. */
    val invite: List<MentionRole> = listOf(MentionRole.OWNER),
    /** Whether a reply in the thread of a question answers it. */
    val answers: Boolean = true,
)
