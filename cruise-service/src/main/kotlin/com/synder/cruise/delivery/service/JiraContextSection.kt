package com.synder.cruise.delivery.service

/**
 * One manager-mapped extra Jira field (`delivery.jira-context-fields`), flattened to text, as it reaches a prompt.
 */
data class JiraContextSection(
    val label: String,
    val text: String,
)
