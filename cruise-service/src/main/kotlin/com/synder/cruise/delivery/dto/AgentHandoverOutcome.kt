package com.synder.cruise.delivery.dto

/** What a QA hand-over's answer came to. */
data class AgentHandoverOutcome(
    val jiraWritten: Boolean,
    val jiraStatus: String?,
    /** Items left out, each with why: code, a link, a path, a dev-tools step, or over the limit. */
    val dropped: List<String> = emptyList(),
    /** Why the hand-over did not finish: the fields did not land — or they did, and the task could not move on. */
    val error: String? = null,
)
