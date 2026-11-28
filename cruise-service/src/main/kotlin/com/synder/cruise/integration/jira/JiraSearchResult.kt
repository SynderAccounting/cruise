package com.synder.cruise.integration.jira

data class JiraSearchResult(
    val issues: List<JiraIssue>,
    val total: Int,
)
