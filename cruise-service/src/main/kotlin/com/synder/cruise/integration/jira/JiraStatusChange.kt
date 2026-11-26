package com.synder.cruise.integration.jira

/** One recorded move of an issue into some status: when it happened and who did it. */
data class JiraStatusChange(
    val to: String,
    val at: java.time.Instant,
    val author: String?,
)
