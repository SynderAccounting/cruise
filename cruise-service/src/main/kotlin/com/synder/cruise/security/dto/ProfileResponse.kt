package com.synder.cruise.security.dto

/**
 * A person's own account as the profile popup shows it. Tokens are reported as saved-or-not, never returned:
 * they leave this service encrypted and never come back out.
 */
data class ProfileResponse(
    val email: String,
    val firstName: String?,
    val lastName: String?,
    val roles: Set<String>,
    val authProvider: String,
    /** The project the request runs in — whose roles [roles] names; null outside an organization. */
    val roleProject: RoleProjectResponse? = null,
)
