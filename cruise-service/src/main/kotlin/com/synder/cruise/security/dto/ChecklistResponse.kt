package com.synder.cruise.security.dto

/**
 * Get started: how far the caller's organization is from its first task, computed from its settings, its agents
 * and its first project — nothing of it is stored. [syncLabel] is the label an issue needs for the Jira sync to take it
 * (`delivery.jira-sync-label`); null when none is set. [suggested]: whether the sidebar offers the checklist while a counted
 * step is not done — the organization's `checklist_suggested`; the page itself is any manager's.
 */
data class ChecklistResponse(
    val organizationName: String,
    val localSessions: Boolean,
    val syncLabel: String?,
    val steps: List<ChecklistStep>,
    val suggested: Boolean,
)
