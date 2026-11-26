package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubClient
import org.springframework.stereotype.Service

/**
 * Puts a pull request's opener into its Assignees field, so GitHub's "assigned to you" views carry the
 * portal's pull requests. The opener is whoever's token ran `gh pr create` — the task owner when they hold
 * a personal token, the shared fallback account otherwise — and the pull request itself already names that
 * account, so it is read back from GitHub rather than derived a second time here.
 *
 * Idempotent without a mark of its own: a pull request that already has ANY assignee is left alone, which
 * is both what makes a retrying caller cheap and what keeps the portal from fighting a person who
 * reassigned the pull request by hand. The caller owns identity (whose token the write runs under) and
 * failure reporting — an assignee is a convenience, so nobody here decides how loudly a refusal matters.
 */
@Service
class PrOpenerAssignerService(
    private val gitHubClient: GitHubClient,
) {
    fun assignOpener(
        org: String,
        repo: String,
        number: Int,
    ) {
        val pr = gitHubClient.getPr(org, repo, number)
        if (pr.assignees.isNotEmpty()) return
        gitHubClient.updatePr(org, repo, number, assignees = listOf(pr.user))
    }
}
