package com.synder.cruise.integration.jira

/**
 * A "Web link" on the issue — Jira's remote issue links, which live beside Key details and Attachments
 * rather than inside the description. A design is as often attached this way as pasted into the body.
 */
data class JiraRemoteLink(
    val url: String,
    val title: String?,
)
