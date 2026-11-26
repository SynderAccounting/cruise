package com.synder.cruise.delivery.dto

import java.time.Instant

/** NEED_CLARIFICATION: the conflicts the task's current Research named between its sources, and whether Jira was asked. */
data class ResearchConflictsView(
    val conflicts: List<String>,
    val foundBy: String,
    val askedAt: Instant,
    /** Whom the Jira comment asked — "the assignee (Name)", "the reporter"; null when nobody could be mentioned. */
    val asked: String?,
    val posted: Boolean,
    val jiraError: String?,
    /** The question stands in the task's Slack channel too, where a reply in its thread answers it. */
    val askedInSlack: Boolean = false,
    /** The answer given in Slack, who gave it (their email, else their name) and when; null while there is none. */
    val answer: String? = null,
    val answeredBy: String? = null,
    val answeredAt: Instant? = null,
)
