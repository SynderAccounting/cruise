package com.synder.cruise.integration.jira.atlassian

/** The tokens of an exchange or a refresh: the refresh token is a new one each time (Atlassian rotates them), when sent. */
class AtlassianTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresInSeconds: Long,
) {
    override fun toString(): String = "AtlassianTokens(expiresInSeconds=$expiresInSeconds)"
}
