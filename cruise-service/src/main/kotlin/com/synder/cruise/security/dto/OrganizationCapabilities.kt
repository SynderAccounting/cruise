package com.synder.cruise.security.dto

/**
 * What the organization's pages offer in this release, read by the UI instead of knowing release numbers. Each turns true
 * with the release that ships it.
 */
data class OrganizationCapabilities(
    /** The Members page's Invitations tab and "Invite people": every organization's. */
    val invitations: Boolean = true,
    /** The Projects page. */
    val projects: Boolean = true,
    /** Organization settings' Profile, Claude and Danger zone tabs, and a project's Claude subscription row. */
    val claudeSubscription: Boolean = true,
    /**
     * Everything QA — the QA phases, Start QA, the QA environment, the Bugs tab, the QA role, the QA agents, the QA settings:
     * only where the organization has QA.
     */
    val qa: Boolean = false,
    /**
     * The integrations the organization may use, by name (`JIRA`, `DATA_API` …, [com.synder.cruise.integration.Integration]):
     * every one but those the platform restricts and has not made available to it. Its settings pages and the Sources tab
     * show no other.
     */
    val integrations: List<String> = emptyList(),
)
