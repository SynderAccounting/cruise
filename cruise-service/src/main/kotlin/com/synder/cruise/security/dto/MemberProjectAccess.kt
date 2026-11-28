package com.synder.cruise.security.dto

data class MemberProjectAccess(
    val projectId: String,
    val roles: List<String>,
    /**
     * Whether they saved a GitHub token for this project: a DEVELOPER's work there runs under it, else under the portal's
     * shared token.
     */
    val hasGithubToken: Boolean = false,
)
