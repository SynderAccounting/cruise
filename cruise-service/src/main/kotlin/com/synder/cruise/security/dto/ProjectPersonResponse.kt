package com.synder.cruise.security.dto

/** One member of the organization as a project's People page shows them. */
data class ProjectPersonResponse(
    val userId: String,
    /** Their first and last name; their address when they have none. */
    val name: String,
    val email: String,
    /** Whether they manage the organization: they reach every project, and the row is not the page's to change. */
    val orgManager: Boolean,
    /** Whether they reach the project: given it, or managing the organization. */
    val access: Boolean,
    /** The roles they hold in the project; empty for none. */
    val roles: List<String>,
    /** Whether they saved a GitHub token for this project: their work there runs under it, else under the portal's shared token. */
    val hasGithubToken: Boolean,
)
