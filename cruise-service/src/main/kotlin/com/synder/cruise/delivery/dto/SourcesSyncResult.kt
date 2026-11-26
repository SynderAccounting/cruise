package com.synder.cruise.delivery.dto

/** Sync sources: each intake of the project, or why it did not run. A source the project does not use is null. */
data class SourcesSyncResult(
    val jira: SyncResult? = null,
    val jiraError: String? = null,
    val github: GitHubSyncResult? = null,
    val githubError: String? = null,
)
