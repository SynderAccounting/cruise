package com.synder.cruise.delivery.dto

/** One manager-mapped extra Jira field — the issue view's other tabs, e.g. "Technical details". */
data class AgentJiraSection(
    val label: String,
    val text: String,
)
