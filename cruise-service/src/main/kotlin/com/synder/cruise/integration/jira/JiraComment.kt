package com.synder.cruise.integration.jira

data class JiraComment(
    val author: String?,
    val created: java.time.Instant?,
    val text: String,
)
