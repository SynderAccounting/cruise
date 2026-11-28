package com.synder.cruise.sources

/** What a snapshot takes from Jira: the attachments, and how many of the issues the ticket links to. */
data class CollectorJiraLimits(
    val attachments: AttachmentLimits,
    val linkedIssues: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("attachments" to attachments.toJson(), "linkedIssues" to linkedIssues)
}
