package com.synder.cruise.notifications

/** The task's Slack channel, as the project sets it up. */
data class SlackChannelSettings(
    /** Whether Slack messages sent to the channel open one for the task; off, they go as direct messages. */
    val enabled: Boolean = false,
    /** Who is invited when the channel opens, besides everyone a message asks for an answer. */
    val invite: List<MentionRole> = DEFAULT_INVITE,
    /** Whether a reply in the thread of a question answers it. */
    val answers: Boolean = true,
    /** Who sees the channel Cruise opens: everyone in the workspace, or only the people invited. */
    val visibility: ChannelVisibility = ChannelVisibility.PUBLIC,
    /** The words that, posted alone in the channel, ask Cruise for the task's status; lower case. Mentioning Cruise asks too. */
    val statusWords: List<String> = DEFAULT_STATUS_WORDS,
) {
    companion object {
        /** The task's owner, and the people the issue names for it: its assignee, its product owners, its QA people. */
        val DEFAULT_INVITE = listOf(MentionRole.OWNER, MentionRole.ASSIGNEE, MentionRole.PRODUCT_OWNER, MentionRole.QA)

        val DEFAULT_STATUS_WORDS = listOf("status", "info")
    }
}
