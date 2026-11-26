package com.synder.cruise.integration

class JiraTransitionException(
    val issueKey: String,
    val targetStatus: String,
) : IntegrationException("Jira", "Cannot transition $issueKey to '$targetStatus' — transition not available")
