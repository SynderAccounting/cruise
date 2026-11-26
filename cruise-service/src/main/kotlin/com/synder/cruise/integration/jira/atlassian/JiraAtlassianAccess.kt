package com.synder.cruise.integration.jira.atlassian

import com.synder.cruise.settings.service.SettingsLookup
import org.springframework.stereotype.Component

/**
 * Whether the open project's Jira is reached through Atlassian — its organization connected it so, and the project
 * has no Jira token of its own ([JiraAtlassianConnections.inUse]) — and how: what the Jira client asks before each call.
 */
@Component
class JiraAtlassianAccess(
    private val connections: JiraAtlassianConnections,
    private val tokens: JiraAtlassianTokens,
    private val oauth: JiraAtlassianOAuth,
    private val lookup: SettingsLookup,
) {
    /** The route of the open project's Jira calls through Atlassian; null when they go to the site with the token. */
    fun route(): JiraAtlassianRoute? {
        val connection = connections.inUse() ?: return null
        val orgId = lookup.tenant()?.orgId ?: return null
        return JiraAtlassianRoute(oauth.apiBase(connection.cloudId), connection.siteUrl, tokens.accessToken(orgId, connection))
    }

    /** The site of the open project's Jira when it is reached through Atlassian — where a person reads an issue. */
    fun site(): String? = connections.inUse()?.siteUrl
}
