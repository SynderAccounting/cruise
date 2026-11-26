package com.synder.cruise.sources.render

/** The task as the portal holds it — what ticket.md says beside Jira's own fields. */
data class TicketTask(
    val issueKey: String,
    val summary: String?,
    val owner: String?,
    val repos: List<TicketRepo>,
)
