package com.synder.cruise.integration.jira.atlassian

import java.time.Instant

/**
 * An organization's Jira connected through Atlassian: the site ([siteUrl], [cloudId]), the Atlassian account it
 * acts as ([account]), the refresh token, and who connected it when. Stored as the JSON of the `JIRA_OAUTH` setting, which
 * is encrypted; its [toString] never shows the token.
 */
class JiraAtlassianConnection(
    val cloudId: String,
    val siteUrl: String,
    val account: String,
    val refreshToken: String,
    val connectedBy: String,
    val connectedAt: Instant,
) {
    fun withRefreshToken(token: String) = JiraAtlassianConnection(cloudId, siteUrl, account, token, connectedBy, connectedAt)

    override fun toString(): String = "JiraAtlassianConnection(site=$siteUrl, account=$account, connectedBy=$connectedBy)"
}
