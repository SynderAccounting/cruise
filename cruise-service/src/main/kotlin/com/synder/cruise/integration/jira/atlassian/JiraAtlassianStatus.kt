package com.synder.cruise.integration.jira.atlassian

import java.time.Instant

/** What Organization settings → Connections → Jira shows of the connection through Atlassian. */
data class JiraAtlassianStatus(
    /** Whether Connect with Atlassian can be offered on this server: its Atlassian app is set up. */
    val available: Boolean,
    val connected: Boolean,
    val siteUrl: String? = null,
    val account: String? = null,
    val connectedBy: String? = null,
    val connectedAt: Instant? = null,
)
