package com.synder.cruise.integration.github

/**
 * The hosts the git credential helper of [com.synder.cruise.delivery.service.GitCredentials] may answer, for the tenant git runs
 * for — set by [PersonalTokenHosts] at start. Unset (a test that builds a git environment by hand), the helper answers any host
 * as it always did.
 */
object GitCredentialHosts {
    @Volatile
    var provider: (() -> String?)? = null

    fun current(): String? = runCatching { provider?.invoke() }.getOrNull()
}
