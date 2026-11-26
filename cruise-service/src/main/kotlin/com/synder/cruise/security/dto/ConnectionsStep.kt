package com.synder.cruise.security.dto

/** Jira's address and account, and GitHub's organization and token, set for the organization (or its open project). */
data class ConnectionsStep(
    val jiraConfigured: Boolean,
    val githubConfigured: Boolean,
    val githubOrg: String?,
    override val missing: List<String>,
    override val counted: Boolean = true,
) : ChecklistStep {
    override val id = "connections"
    override val done: Boolean get() = missing.isEmpty()
}
