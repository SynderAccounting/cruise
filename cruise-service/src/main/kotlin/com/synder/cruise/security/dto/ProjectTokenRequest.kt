package com.synder.cruise.security.dto

/** A GitHub token for one project: blank clears it, and the project's work runs under the portal's shared token again. */
data class ProjectTokenRequest(
    val githubToken: String? = null,
)
