package com.synder.cruise.integration.jira

data class JiraIssue(
    val key: String,
    val summary: String,
    val status: String,
    val issueType: String,
    val assignee: String?,
    /** Jira hides this unless the instance allows it; null is the normal case on Cloud. */
    val assigneeEmail: String? = null,
    /** Jira Cloud account ids — what an ADF mention needs. Null when the field is empty or hidden. */
    val assigneeAccountId: String? = null,
    val reporterAccountId: String? = null,
    /** As [assigneeEmail], the reporter's: what Slack finds them by. */
    val reporterEmail: String? = null,
    val qaUsers: List<String>,
    val score: Double?,
    val flagged: Boolean,
    val flagComment: String?,
    val parentKey: String?,
    val fixVersions: List<String>,
    val migrationConfigChanges: String?,
    val subtasks: List<String>,
    val timeSpentSeconds: Long?,
    val aggregateTimeSpentSeconds: Long?,
    /** Jira labels, verbatim. Read so the portal can tell a dev-testing issue from any other. */
    val labels: List<String> = emptyList(),
    val affectedProducts: List<String>,
    val affectedProjects: List<String>,
    val customFields: Map<String, Any?>,
    val testServer: String? = null,
    val description: String? = null,
    /**
     * The category Jira files [status] under — `new`, `indeterminate` or `done` — the same three in every workflow,
     * whatever its statuses are called. `done` means the issue is closed there. Null when Jira did not say.
     */
    val statusCategory: String? = null,
)
