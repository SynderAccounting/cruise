package com.synder.cruise.security.dto

/**
 * The project a person's request runs in, as the profile names it: whose roles it shows, and whether they saved a GitHub
 * token for it — what a DEVELOPER's work there runs under.
 */
data class RoleProjectResponse(
    val id: String,
    val key: String,
    val name: String,
    val organizationId: String,
    val organizationName: String,
    /** Whether the person saved a GitHub token for this project — never the token. */
    val hasGithubToken: Boolean,
)
