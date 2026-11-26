package com.synder.cruise.integration.jira.atlassian

/** Atlassian refused a code or a refresh token — `invalid_grant` once the person revoked the app or the token expired. */
class AtlassianRefused(
    val error: String,
    description: String?,
    val status: Int,
) : RuntimeException("Atlassian refused ($status): $error${description?.let { " - $it" }.orEmpty()}")
