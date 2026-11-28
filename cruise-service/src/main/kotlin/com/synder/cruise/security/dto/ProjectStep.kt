package com.synder.cruise.security.dto

/** Its first live project — null key and name while it has none — with a Jira project, a repository, and the Jira sync on. */
data class ProjectStep(
    val projectKey: String?,
    val projectName: String?,
    override val missing: List<String>,
    override val counted: Boolean = true,
) : ChecklistStep {
    override val id = "project"
    override val done: Boolean get() = missing.isEmpty()
}
