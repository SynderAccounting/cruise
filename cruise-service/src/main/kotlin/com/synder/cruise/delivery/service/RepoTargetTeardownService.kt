package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Discards one attempt's footprint for a single repo/branch pair: closes the PR, deletes the branch on GitHub, releases
 * THAT repo's worktree and drops the local branch.
 *
 * The worktree release is per repository, not per branch group: a task's repositories share one branch name, so their
 * worktrees are siblings under `.worktrees/{branch}/{repo}` and releasing the group would take down repositories this
 * teardown was not asked about (a scoped full rework, or a bug-fix rework keeping merged repos' PR rows).
 *
 * Every step is best-effort and failures come back as warnings, because callers must finish their DB teardown even when
 * GitHub is unreachable. Shared by [FullReworkService] (discard an attempt, keep the target) and
 * [DeliveryService.setRepoTargets] (the repo left the task); a separate service because FullReworkService already
 * depends on DeliveryService and the reverse call would close a Spring dependency cycle.
 */
@Service
class RepoTargetTeardownService(
    private val gitHubClient: GitHubClient,
    private val workspaceManager: SessionWorkspaceManager,
    private val gitExecutor: GitExecutor,
    private val deliverySettingsResolver: DeliverySettingsResolver,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    /**
     * @param deleteRemoteBranch false when the branch was never pushed (GitHub answers 422, the warning would be noise).
     * @return human-readable warnings; empty when every step succeeded.
     */
    fun teardown(
        repo: String,
        branch: String,
        prUrl: String?,
        deleteRemoteBranch: Boolean,
    ): List<String> {
        val warnings = mutableListOf<String>()

        onGitHub(repo, branch, GitHubPrUrl.parse(prUrl)?.number, deleteRemoteBranch, warnings)
        runCatching { workspaceManager.release(repo, branch) }
            .onFailure { warnings += "Could not release the worktree for $repo/$branch: ${it.message}" }
        deleteLocalBranch(repo, branch)?.let { warnings += it }

        if (warnings.isNotEmpty()) {
            logger.warn { "teardown of $repo/$branch left ${warnings.size} warning(s): $warnings" }
        }
        return warnings
    }

    /**
     * The GitHub half of [teardown] (close the PR, delete the remote branch and its tracking ref) for a discarded
     * external attempt a LOCAL IMPLEMENT is about to replace. The local branch stays: a Full rework cut it fresh and
     * it carries the re-run analysis the session builds on.
     */
    fun teardownRemote(
        repo: String,
        branch: String,
        prUrl: String?,
    ): List<String> {
        val warnings = mutableListOf<String>()
        onGitHub(repo, branch, GitHubPrUrl.parse(prUrl)?.number, deleteBranch = true, warnings)
        val clone = RepoNames.directory(reposBasePath, repo)
        if (File(clone, ".git").exists()) gitExecutor.run(clone, listOf("update-ref", "-d", "refs/remotes/origin/$branch"))
        if (warnings.isNotEmpty()) logger.warn { "remote teardown of $repo/$branch left ${warnings.size} warning(s): $warnings" }
        return warnings
    }

    /** The GitHub steps, each best-effort. With no GitHub organization set that is one warning, never a failure. */
    private fun onGitHub(
        repo: String,
        branch: String,
        number: Int?,
        deleteBranch: Boolean,
        warnings: MutableList<String>,
    ) {
        if (number == null && !deleteBranch) return
        val org = GitHubOrgName.of(deliverySettingsResolver)
        if (org == null) {
            warnings += "Left on GitHub in $repo: ${GitHubOrgName.NOT_SET}"
            return
        }
        number?.let {
            runCatching { gitHubClient.closePr(org, repo, it) }
                .onFailure { e -> warnings += "Could not close PR #$it in $repo: ${reason(e, org, repo)}" }
        }
        if (deleteBranch) {
            runCatching { gitHubClient.deleteBranch(org, repo, branch) }
                .onFailure { warnings += "Could not delete remote branch $branch in $repo: ${reason(it, org, repo)}" }
        }
    }

    /** Why a step failed. A refused token answers 404, which reads as "the PR is already gone" and makes an operator stop looking. */
    private fun reason(
        error: Throwable,
        org: String,
        repo: String,
    ): String =
        GitHubAuthTrouble.explain(error, org, repo, TaskGitHubIdentityService.currentTokenOwner()) ?: (error.message ?: error.javaClass.simpleName)

    /** The main clone never stands on a task branch: sessions work in worktrees, released above. */
    private fun deleteLocalBranch(
        repo: String,
        branch: String,
    ): String? {
        val clone = RepoNames.directory(reposBasePath, repo)
        if (!File(clone, ".git").exists()) return null
        // Deleting the branch on GitHub does not remove the local remote-tracking ref; without this a later branch cut
        // would start at origin/{branch} and resurrect the discarded attempt.
        gitExecutor.run(clone, listOf("update-ref", "-d", "refs/remotes/origin/$branch"))
        val result = gitExecutor.run(clone, listOf("branch", "-D", branch))
        return if (result.ok || result.output.contains("not found")) {
            null
        } else {
            "Could not delete local branch $branch in $repo: ${result.output.take(200)}"
        }
    }
}
