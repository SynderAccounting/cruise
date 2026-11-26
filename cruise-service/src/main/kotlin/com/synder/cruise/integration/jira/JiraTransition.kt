package com.synder.cruise.integration.jira

data class JiraTransition(
    val id: String,
    val name: String,
    /** Destination status this transition lands the issue in (`to.name` from the Jira API). */
    val toStatus: String? = null,
)
