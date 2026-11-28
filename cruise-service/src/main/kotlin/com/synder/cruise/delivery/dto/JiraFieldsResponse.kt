package com.synder.cruise.delivery.dto

import com.synder.cruise.integration.jira.JiraIssueField

/** Answer to "what fields does this issue have, and do the ids the portal reads exist on it?". */
data class JiraFieldsResponse(
    val issueKey: String,
    val summary: String?,
    val fields: List<JiraIssueField>,
    val portalFields: List<JiraFieldRefDto>,
)
