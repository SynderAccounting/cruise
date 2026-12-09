package com.synder.cruise.notifications.slack.decision

import java.util.UUID

/**
 * The form "Post decision to Jira" opens: one text, the decision as it goes into the task's Jira issue. It carries the task and
 * the channel it was opened from, which Slack hands back with what was written.
 */
object DecisionModal {
    const val CALLBACK_ID = "cruise_post_decision"
    const val BLOCK = "decision_block"
    const val ACTION = "decision_input"

    /** The most a decision may say: a Jira comment, read by people. */
    const val MAX_LENGTH = 3000

    fun view(
        taskId: UUID,
        issueKey: String,
        channel: String,
    ): Map<String, Any?> =
        mapOf(
            "type" to "modal",
            "callback_id" to CALLBACK_ID,
            "private_metadata" to "$taskId|$channel",
            "title" to plain("Post decision to Jira"),
            "submit" to plain("Post"),
            "close" to plain("Cancel"),
            "blocks" to
                listOf(
                    mapOf(
                        "type" to "input",
                        "block_id" to BLOCK,
                        "label" to plain("The decision on $issueKey"),
                        "hint" to plain("It goes into the Jira issue as a comment, signed with your name."),
                        "element" to
                            mapOf(
                                "type" to "plain_text_input",
                                "action_id" to ACTION,
                                "multiline" to true,
                                "max_length" to MAX_LENGTH,
                            ),
                    ),
                ),
        )

    /** The task and the channel a submitted form carries; null when it carries neither. */
    fun taskAndChannel(privateMetadata: String?): Pair<UUID, String>? {
        val (task, channel) = privateMetadata?.split('|', limit = 2)?.takeIf { it.size == 2 } ?: return null
        return runCatching { UUID.fromString(task) }.getOrNull()?.let { it to channel }
    }

    private fun plain(text: String) = mapOf("type" to "plain_text", "text" to text)
}
