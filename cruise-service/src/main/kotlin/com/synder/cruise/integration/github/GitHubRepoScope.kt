package com.synder.cruise.integration.github

/**
 * The repositories the portal actually works in.
 *
 * Declared here so that anything which only needs to ask "can this token see our repositories?" — the token
 * test in Settings, for one — can do it without reaching into the delivery module for its settings. The
 * delivery module provides the implementation.
 */
interface GitHubRepoScope {
    /** The GitHub organization the portal's repositories live in. */
    fun org(): String

    /** Every repository the portal is configured to work in; empty when none are configured yet. */
    fun targetRepos(): List<String>
}
