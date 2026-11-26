package com.synder.cruise.notifications.service

import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.ChannelOutcome

/** What telling people about an event came to: one outcome per target of every message sent on it. */
data class NotificationResult(
    val outcomes: List<ChannelOutcome> = emptyList(),
) {
    /** The Jira comment a question became, when it reached Jira. */
    val jiraComment get() = outcomes.firstOrNull { it.channel == ChannelIds.JIRA && it.delivered && it.jiraComment != null }?.jiraComment

    /** The Slack message a question became in the task's channel, when it did. */
    val slackMessage get() = outcomes.firstOrNull { it.delivered && it.slackMessage != null }?.slackMessage

    /** Why nothing reached anybody: every refusal, joined; null when something was delivered or nothing was tried. */
    val failure: String?
        get() =
            if (outcomes.any { it.delivered } ||
                outcomes.isEmpty()
            ) {
                null
            } else {
                outcomes.mapNotNull { it.error?.let { e -> "${it.target}: $e" } }.joinToString("; ")
            }
}
