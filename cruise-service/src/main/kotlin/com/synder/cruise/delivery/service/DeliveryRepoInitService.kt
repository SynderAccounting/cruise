package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.domain.DeliveryRepo
import com.synder.cruise.delivery.dto.RepoAgentsFileResponse
import com.synder.cruise.delivery.dto.RepoInitProgressEvent
import com.synder.cruise.delivery.dto.RepoInitStatusResponse
import com.synder.cruise.delivery.dto.RepoInitStepStatus
import com.synder.cruise.delivery.dto.RepoInitSummary
import com.synder.cruise.delivery.dto.RepoRefreshInfo
import com.synder.cruise.delivery.dto.RepoState
import com.synder.cruise.delivery.dto.RepoStatus
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Clones the configured Target repos (that aren't already present) into the repos base path.
 * Idempotent (missing-only), single-flight per project, background, with live WS progress. The token is
 * resolved per-user (falling back to the Settings GITHUB_TOKEN) and injected per git command
 * by [GitExecutor] — never written to disk.
 */
@Service
class DeliveryRepoInitService(
    private val settings: DeliverySettingsResolver,
    private val credentialResolver: CredentialResolver,
    private val userTokenService: UserTokenService,
    private val gitExecutor: GitExecutor,
    private val wsPublisher: WebSocketEventPublisher,
    private val agentsFileService: AgentsFileService,
    private val repoRepository: com.synder.cruise.delivery.repository.DeliveryRepoRepository,
    private val nodeModulesProvisioner: NodeModulesProvisioner,
    private val sources: SourceSettings,
    /** Clones — and the npm installs after them — serve local sessions only ([LocalSessionPolicy]). */
    private val localSessions: LocalSessionPolicy,
) {
    private val reposBasePath: String
        get() = settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
    private val executor = Executors.newSingleThreadExecutor()

    /** The projects' roots whose initialization is running now. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    fun status(): RepoInitStatusResponse {
        val meta = repoRepository.findAll().associateBy { it.name }
        return RepoInitStatusResponse(
            basePath = reposBasePath,
            inProgress = reposBasePath in running,
            repos =
                targetRepos().map { repo ->
                    val state = stateOf(repo)
                    RepoStatus(
                        repo = repo,
                        state = state,
                        localPath = RepoNames.directory(reposBasePath, repo).absolutePath,
                        agentsFile = if (state == RepoState.PRESENT) agentsFileService.info(repo) else null,
                        refresh =
                            meta[repo]?.let {
                                RepoRefreshInfo(
                                    lastFetchedAt = it.lastFetchedAt?.toString(),
                                    status = it.lastFetchStatus?.name,
                                    error = it.lastFetchError,
                                )
                            },
                    )
                },
        )
    }

    fun isTargetRepo(repo: String): Boolean = targetRepos().contains(repo)

    fun isRepoPresent(repo: String): Boolean = stateOf(repo) == RepoState.PRESENT

    /** [repo]'s guide for agents — its AGENTS.md — for preview and download; null when its clone has none. */
    fun agentsFileContentOrNull(repo: String): RepoAgentsFileResponse? = agentsFileService.content(repo)

    /** Starts generating or updating [repo]'s AGENTS.md; answers the name of the engine that runs it ([AgentsFileService.start]). */
    fun startAgentsFile(repo: String): String = agentsFileService.start(repo)

    /**
     * Starts the background clone. Throws [IllegalStateException] if a run is already active for the project, and
     * [LocalSessionRefused] when the project's work does not run on this server.
     */
    fun startInit(userEmail: String) {
        localSessions.check(claude = false)
        val root = reposBasePath
        // Resolved before the project is marked running: a lookup that throws must not leave it "in progress" with
        // nothing behind it — that would refuse every attempt after until a restart.
        val org = GitHubOrgName.require(settings)
        val token = resolveToken(userEmail)
        if (!running.add(root)) {
            throw IllegalStateException("Repository initialization already in progress")
        }
        executor.submit(
            TenantContext.wrap {
                try {
                    runInit(org, token)
                } catch (e: Exception) {
                    logger.error(e) { "Repo init run failed" }
                } finally {
                    running.remove(root)
                }
            },
        )
    }

    private fun runInit(
        org: String,
        token: String?,
    ) {
        File(reposBasePath).mkdirs()
        var cloned = 0
        var failed = 0
        var skipped = 0
        for (repo in targetRepos()) {
            when (stateOf(repo)) {
                RepoState.PRESENT -> Unit
                RepoState.NOT_A_GIT_REPO -> {
                    skipped++
                    publish(repo, RepoInitStepStatus.SKIPPED, "directory exists but is not a git repo")
                }
                RepoState.MISSING -> {
                    publish(repo, RepoInitStepStatus.CLONING, null)
                    val target = RepoNames.directory(reposBasePath, repo)
                    val result = gitExecutor.clone(sources.git().cloneUrlOf(org, repo), target, token)
                    if (result.ok) {
                        cloned++
                        val row = repoRepository.findByName(repo) ?: DeliveryRepo(name = repo)
                        row.clonedAt = java.time.Instant.now()
                        repoRepository.save(row)
                        // A clone with no node_modules gives every session that follows an agent that
                        // cannot run eslint or tsc. Minutes here, on a background init, buy seconds of
                        // hardlink warm-up per session afterwards.
                        if (settings.npmProvisionEnabled()) {
                            publish(repo, RepoInitStepStatus.CLONING, "installing npm dependencies…")
                            nodeModulesProvisioner.ensureInstalled(target).forEach { logger.info { "repo init: $it" } }
                        }
                        publish(repo, RepoInitStepStatus.DONE, null)
                    } else {
                        failed++
                        AgentFiles.deleteTree(target, File(reposBasePath))
                        publish(repo, RepoInitStepStatus.FAILED, cloneFailure(result.output, token))
                    }
                }
            }
        }
        wsPublisher.publishRepoInitProgress(
            RepoInitProgressEvent(
                type = "finished",
                summary = RepoInitSummary(total = cloned + failed + skipped, cloned = cloned, failed = failed, skipped = skipped),
            ),
        )
    }

    /**
     * The token the clones run under: the one [userEmail] saved for the project the request runs in, else the portal's.
     */
    internal fun resolveToken(userEmail: String): String? =
        userTokenService.githubTokenFor(userEmail, TenantContext.get()?.projectId)
            ?: credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)

    private fun targetRepos(): List<String> = RepoNames.configured(settings)

    private fun stateOf(repo: String): RepoState {
        val dir = RepoNames.directory(reposBasePath, repo)
        return when {
            !dir.exists() -> RepoState.MISSING
            File(dir, ".git").exists() -> RepoState.PRESENT
            else -> RepoState.NOT_A_GIT_REPO
        }
    }

    private fun publish(
        repo: String,
        status: RepoInitStepStatus,
        message: String?,
    ) = wsPublisher.publishRepoInitProgress(
        RepoInitProgressEvent(type = "progress", repo = repo, status = status, message = message),
    )

    /**
     * What a failed clone says on the page: git's last words — and before them, when there was no token to clone with,
     * what is most likely behind them, since git itself only says it could not read a username.
     */
    internal fun cloneFailure(
        output: String,
        token: String?,
    ): String {
        val gitSaid = output.takeLast(GIT_OUTPUT_TAIL).trim()
        return if (token == null) "$NO_GITHUB_TOKEN $gitSaid".trim() else gitSaid
    }

    internal companion object {
        /** How much of git's output a failed clone shows. */
        const val GIT_OUTPUT_TAIL = 500

        /** What a failed clone says first when neither the person nor the organization has a GitHub token. */
        const val NO_GITHUB_TOKEN =
            "No GitHub token to clone with: save yours for this project in My profile → GitHub tokens, or set the organization's in " +
                "Organization settings → Connections → GitHub."
    }
}
