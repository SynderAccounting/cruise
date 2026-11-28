package com.synder.cruise.integration.jira.atlassian

import java.util.UUID

/** A Connect with Atlassian on its way to Atlassian and back: the organization it connects, and the manager who started it. */
data class JiraConnectIntent(
    val orgId: UUID,
    val email: String,
)
