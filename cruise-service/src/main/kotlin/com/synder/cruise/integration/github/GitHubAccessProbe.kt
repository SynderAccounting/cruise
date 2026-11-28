package com.synder.cruise.integration.github

import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Whether a GitHub token can actually READ the repositories the portal works in.
 *
 * `GET /user` — the cheapest check — succeeds for any live token, including one that has
 * no access to the organization at all. That made "Test: OK" in Settings → My Tokens a promise the token
 * could not keep: the first real call would come back 404 and look like a missing pull request. One `GET
 * /repos/{org}/{repo}` per repository is the cheapest question that has the honest answer.
 */
@Component
class GitHubAccessProbe(
    private val gitHubClient: GitHubClient,
    private val repoScope: GitHubRepoScope,
) {
    /**
     * The repositories out of [repos] that [token] cannot read, with the status GitHub answered. Empty when
     * it can read them all.
     *
     * A repository whose probe could not be made at all (a connection reset, a 5xx) is left out: that says
     * something about GitHub, not about the token, and reporting it as an access problem would send the
     * owner to rotate a token that is fine.
     */
    fun unreadable(
        token: String,
        repos: List<String>,
    ): List<RepoAccess> {
        val probed = repos.filter { it.isNotBlank() }.distinct()
        // Nothing to probe, nothing to read an organization for: a person in no organization yet — or one with no
        // GitHub organization set — testing their token must get OK, not a "Set the GitHub organization…" they cannot act on.
        if (probed.isEmpty()) return emptyList()
        val org = repoScope.org()
        if (probed.size > MAX_PROBES) {
            logger.warn { "GitHub access probe covers the first $MAX_PROBES of ${probed.size} repositories" }
        }
        return probed.take(MAX_PROBES).mapNotNull { repo ->
            val status =
                try {
                    gitHubClient.repoAccessStatus(token, org, repo)
                } catch (e: Exception) {
                    logger.debug { "Could not probe $org/$repo: ${e.message}" }
                    return@mapNotNull null
                }
            if (status in 200..299) null else RepoAccess(repo, status)
        }
    }

    /** The same over every repository the portal is configured to work in. */
    fun unreadableTargets(token: String): List<RepoAccess> = unreadable(token, repoScope.targetRepos())

    /**
     * One sentence naming what the token cannot reach and what to do about it. [tokenOwner] is whose token
     * it is, or null for the portal's own.
     */
    fun describe(
        tokenOwner: String?,
        problems: List<RepoAccess>,
    ): String {
        val org = repoScope.org()
        val worst = problems.minByOrNull { it.status } ?: return ""
        val names = problems.joinToString(", ") { "$org/${it.repo} (${it.status})" }
        return "${GitHubAuthTrouble.whose(tokenOwner)} cannot read $names. " +
            "${GitHubAuthTrouble.meaning(worst.status, "$org/${worst.repo}").replaceFirstChar { it.uppercase() }} " +
            GitHubAuthTrouble.fixHint(tokenOwner)
    }

    companion object {
        /** A guard, not a policy: the configured repository list is a handful, and each probe is a round-trip. */
        const val MAX_PROBES = 10
    }
}
