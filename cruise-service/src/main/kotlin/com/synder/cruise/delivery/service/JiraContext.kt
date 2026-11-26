package com.synder.cruise.delivery.service

import com.synder.cruise.integration.jira.JiraComment

data class JiraContext(
    val description: String?,
    val acceptanceCriteria: String?,
    val issueType: String?,
    val affectedProducts: String?,
    val priority: String?,
    /** The configured extra fields, in the setting's order, empty ones dropped. */
    val customSections: List<JiraContextSection> = emptyList(),
    /** Absolute paths of the ticket's image attachments, already downloaded by the portal. */
    val attachmentPaths: List<String> = emptyList(),
    /**
     * The ticket's discussion, oldest first, minus the portal's own bot comments (requirements often arrive as a comment).
     */
    val comments: List<JiraComment> = emptyList(),
    /**
     * Exactly what the portal managed to read out of Jira. The agent cannot reach Jira, so without this it cannot tell "no attachments"
     * from "the portal gave me none".
     */
    val sourceNotes: List<String> = emptyList(),
)
