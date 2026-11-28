package com.synder.cruise.integration.jira.atlassian

/** One Atlassian site a token reaches: its cloud id, address, name and the scopes granted on it. */
data class AtlassianSite(
    val cloudId: String,
    val url: String,
    val name: String,
    val scopes: List<String>,
)
