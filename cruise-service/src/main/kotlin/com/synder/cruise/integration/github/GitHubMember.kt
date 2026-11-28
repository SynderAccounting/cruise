package com.synder.cruise.integration.github

/**
 * A member of the GitHub organization, as `/orgs/{org}/members` reports them.
 *
 * That listing carries no real name — only the login, the id and the avatar — and a name per member would
 * cost one request each, so the reviewer picker shows what the listing gives.
 */
data class GitHubMember(
    val login: String,
    val id: Long?,
    val avatarUrl: String?,
)
