package com.synder.cruise.notifications

import com.synder.cruise.integration.jira.JiraPostedComment

/** What one channel did with a message for one of its targets: delivered, or why not. */
data class ChannelOutcome(
    val channel: String,
    /** Whom or where: an issue key, `#acme-142`, a person. */
    val target: String,
    val delivered: Boolean,
    val error: String? = null,
    /** The Jira comment a question became. */
    val jiraComment: JiraPostedComment? = null,
    /** The Slack message a question became, in the task's channel. */
    val slackMessage: SlackMessageRef? = null,
    /** The message reached its target, but not everyone it was to mention could be found. */
    val unmentioned: List<String> = emptyList(),
)
