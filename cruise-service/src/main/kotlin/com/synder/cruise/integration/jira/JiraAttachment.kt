package com.synder.cruise.integration.jira

data class JiraAttachment(
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val contentUrl: String,
)
