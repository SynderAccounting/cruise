package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.domain.DeliveryRepo
import com.synder.cruise.delivery.domain.RepoRefreshStatus
import com.synder.cruise.delivery.repository.DeliveryRepoRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Runs `git fetch origin` across the configured Target repos that are already cloned (PRESENT),
 * keeping remote-tracking refs current so task branches are cut from an up-to-date base. Single-flight
 * per project, background, token resolved per-user (falling back to Settings GITHUB_TOKEN). Mirrors
 * [DeliveryRepoInitService]. Fetch is best-effort per repo: one failure is recorded and does not
 * stop the rest. MISSING repos are left to Initialize.
 */
@Service
class DeliveryRepoRefreshService(
    private val settings: DeliverySettingsResolver,
    private val credentialResolver: CredentialResolver,
    private val userTokenService: UserTokenService,
    private val gitExecutor: GitExecutor,
    private val repoRepository: DeliveryRepoRepository,
    private val nodeModulesProvisioner: NodeModulesProvisioner,
    /** Fetches — and the npm installs after them — serve local sessions only ([LocalSessionPolicy]). */
    private val localSessions: LocalSessionPolicy,
) {
    private val reposBasePath: String
        get() = settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
    private val executor = Executors.newSingleThreadExecutor()

    /** The projects' roots whose refresh is running now. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    fun isRefreshing(): Boolean = reposBasePath in running

    /**
     * Starts the background refresh. Throws [IllegalStateException] if one is already running for the project, and
     * [LocalSessionRefused] when the project's work does not run on this server — which the scheduled pass skips quietly.
     */
    fun startRefresh(triggeredBy: String) {
        localSessions.check(claude = false)
        val root = reposBasePath
        // Resolved before the project is marked running: a lookup that throws must not leave it "in progress" with
        // nothing behind it — that would refuse every attempt after until a restart.
        val token = resolveToken(triggeredBy)
        if (!running.add(root)) {
            throw IllegalStateException("Repository refresh already in progress")
        }
        executor.submit(
            TenantContext.wrap {
                try {
                    refreshAll(triggeredBy, token)
                } catch (e: Exception) {
                    logger.error(e) { "Repo refresh run failed" }
                } finally {
                    running.remove(root)
                }
            },
        )
    }

    /** Scheduler entry: gated by REPO_REFRESH_ENABLED; skips silently if one is already running. */
    fun scheduledRefresh() {
        if (!settings.getBoolean(DeliverySettingKeys.REPO_REFRESH_ENABLED, true)) return
        try {
            startRefresh("scheduler")
        } catch (e: IllegalStateException) {
            logger.debug { "Scheduled repo refresh skipped: ${e.message}" }
        }
    }

    /**
     * The work loop — visible for tests. Fetches every PRESENT repo and upserts its row. Each repository's git work runs
     * under its clone's lock ([RepoLocks]): a phase start preparing a worktree of the same clone waits for the reset, and
     * the reset waits for a preparation under way. The npm install after it runs under the clone's node_modules lock
     * alone, so no phase start waits for npm.
     */
    internal fun refreshAll(
        triggeredBy: String,
        token: String?,
    ) {
        for (repo in targetRepos()) {
            if (!isPresent(repo)) continue
            val dir = RepoNames.directory(reposBasePath, repo)
            val result = RepoLocks.withLock(dir) { refreshClone(dir, repo, token) }
            record(repo, triggeredBy, result)
            // After the fast-forward, because that is when a new package-lock.json arrives. Cheap when nothing changed (a
            // stamp comparison), minutes when it did — which is why it lives on this background pass, never on a phase
            // start, and outside the clone's lock (ensureInstalled holds the clone's node_modules lock instead).
            if (result.ok && settings.npmProvisionEnabled()) {
                nodeModulesProvisioner.ensureInstalled(dir).forEach { logger.info { "repo refresh: $it" } }
            }
        }
    }

    /** Upserts [repo]'s row with how its fetch went. */
    private fun record(
        repo: String,
        triggeredBy: String,
        result: GitResult,
    ) {
        val entity = repoRepository.findByName(repo) ?: DeliveryRepo(name = repo)
        entity.lastFetchedAt = Instant.now()
        entity.lastRefreshedBy = triggeredBy
        if (result.ok) {
            entity.lastFetchStatus = RepoRefreshStatus.SUCCESS
            entity.lastFetchError = null
        } else {
            entity.lastFetchStatus = RepoRefreshStatus.FAILED
            entity.lastFetchError = result.output.takeLast(500)
        }
        repoRepository.save(entity)
    }

    /** The clone's git work: the fetch, and after a successful one the fast-forward; answers how the fetch went. */
    private fun refreshClone(
        dir: File,
        repo: String,
        token: String?,
    ): GitResult {
        val result = gitExecutor.run(dir, listOf("fetch", "origin"), token)
        if (result.ok) fastForwardMainClone(dir, repo)
        return result
    }

    /**
     * After a successful fetch, fast-forwards the main clone's working tree to origin/{base} so the
     * on-disk code stays current — chat and AGENTS.md generation run against the main clone, not the
     * per-session worktrees. Best-effort: any git failure is logged and never fails the refresh.
     * Untracked files (the generated AGENTS.md) are left intact by reset.
     */
    private fun fastForwardMainClone(
        dir: File,
        repo: String,
    ) {
        // A project that named no base branch has nothing to fast-forward to.
        val base = BaseBranch.of(settings) ?: return
        val originBase = "origin/$base"
        if (!gitExecutor.run(dir, listOf("rev-parse", "--verify", "--quiet", originBase)).ok) return
        val head = gitExecutor.run(dir, listOf("rev-parse", "--abbrev-ref", "HEAD"))
        if (head.ok && head.output.trim() != base) {
            val checkout = gitExecutor.run(dir, listOf("checkout", base))
            if (!checkout.ok) {
                logger.warn { "repo refresh: cannot checkout $base in $repo to fast-forward: ${checkout.output.takeLast(200)}" }
                return
            }
        }
        val reset = gitExecutor.run(dir, listOf("reset", "--hard", originBase))
        if (reset.ok) {
            logger.info { "repo refresh: fast-forwarded $repo to $originBase" }
        } else {
            logger.warn { "repo refresh: fast-forward to $originBase failed for $repo: ${reset.output.takeLast(200)}" }
        }
    }

    /**
     * The token the fetches run under: the one [userEmail] saved for the project the refresh runs in, else the portal's,
     * which the scheduler's refresh always uses.
     */
    private fun resolveToken(userEmail: String): String? =
        userTokenService.githubTokenFor(userEmail, TenantContext.get()?.projectId)
            ?: credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)

    private fun targetRepos(): List<String> = RepoNames.configured(settings)

    private fun isPresent(repo: String): Boolean = File(RepoNames.directory(reposBasePath, repo), ".git").exists()
}
