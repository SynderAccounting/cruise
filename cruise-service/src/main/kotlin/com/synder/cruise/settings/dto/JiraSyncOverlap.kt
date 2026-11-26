package com.synder.cruise.settings.dto

/**
 * Another live project of the organization whose Jira sync takes the issues the open project's sync takes: the same Jira
 * host and project, and sync labels that meet — the same label, or none on either side.
 */
data class JiraSyncOverlap(
    /** The other project's key in the portal — its address. */
    val projectKey: String,
    val projectName: String,
    /** The Jira project both sync. */
    val jiraProjectKey: String,
    /** The other project's sync label; null when it takes every ready issue of the Jira project. */
    val syncLabel: String?,
)
