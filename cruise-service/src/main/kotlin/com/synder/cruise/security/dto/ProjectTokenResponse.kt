package com.synder.cruise.security.dto

/** One project a person reaches, as My profile → GitHub tokens lists it: whether they saved a token for it. */
data class ProjectTokenResponse(
    val projectId: String,
    val projectKey: String,
    val projectName: String,
    val organizationId: String,
    val organizationSlug: String,
    val organizationName: String,
    /** Whether the person saved a GitHub token for this project — never the token. */
    val hasGithubToken: Boolean,
)
