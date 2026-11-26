package com.synder.cruise.integration.jira.atlassian

/** Where the open project's Jira calls go through Atlassian: its API's base, the site it is, and a live access token. */
class JiraAtlassianRoute(
    val apiBase: String,
    val siteUrl: String,
    val accessToken: String,
) {
    override fun toString(): String = "JiraAtlassianRoute(apiBase=$apiBase, siteUrl=$siteUrl)"
}
