package com.synder.cruise.integration.jira

/** What Jira recorded for a comment the portal just posted: its id and Jira's own `created` clock. */
data class JiraPostedComment(
    val id: String?,
    val created: java.time.Instant?,
)
