package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.ProjectReach
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Whose GitHub account a task's work runs under: the token of the portal user who owns it, so each PR, push and review
 * request is authored by the person responsible rather than one shared bot. The owner is [DeliveryTask.operatorEmail]
 * (claimed by the first person to drive a phase, never silently reassigned), else [DeliveryTask.startedBy], else
 * [DeliveryTask.assigneeEmail] (Jira's assignee). The token is the one that person saved for the task's project
 * ([UserTokenService.githubTokenFor]). Only when they saved none does the work fall back to the bot, and
 * [identityNote] says so.
 *
 * The switch uses [CredentialResolver]'s thread-local override: `GitHubClient`, the agent process env (`GH_TOKEN` for
 * `gh pr create`) and the portal's `git push` all read `GITHUB_TOKEN` from the resolver, so wrapping the work covers all
 * three. Being thread-local, the wrap must be where the work runs (a session callback or scheduler tick, not the
 * request that queued it).
 *
 * The wrap covers work GitHub records (pull requests, pushes, merges, review requests). Reads inside it opt out through
 * [asPortal]: they leave nothing to attribute, and one person's token only adds its blind spots.
 */

@Service
class TaskGitHubIdentityService(
    private val userTokenService: UserTokenService,
    private val userRepository: UserRepository,
    private val gitHubClient: GitHubClient,
    private val accessProbe: GitHubAccessProbe,
    private val credentialResolver: CredentialResolver,
    private val reach: ProjectReach,
    private val projects: ProjectRepository,
    /** Where a person's token may go ([PersonalTokenHosts]); null only in tests. */
    private val personalTokenHosts: PersonalTokenHosts? = null,
) {
    /** Token to its account, so authoring a commit costs no `GET /user`. Keyed by the token, so a rotated token never meets a stale entry. */
    private val accountsByToken = ConcurrentHashMap<String, GitAuthor>()

    /**
     * The portal user responsible for the task, or null: the claimed owner, else who created it by hand, else Jira's
     * assignee, each only while a member who reaches the task's project on an enabled account ([ProjectReach]). Someone
     * removed, who lost the project or was disabled stops counting at once, so their token stops pushing commits;
     * with nobody left the work runs under the portal's own account.
     */
    fun ownerOf(task: DeliveryTask): String? =
        sequenceOf(task.operatorEmail, task.startedBy, task.assigneeEmail)
            .mapNotNull(::person)
            .firstOrNull { reachesTaskProject(it, task) }

    /** Whether [email] is an enabled account of a member who reaches [task]'s project; a task with no project yet asks only for the account. */
    fun worksIn(
        email: String,
        task: DeliveryTask,
    ): Boolean {
        val person = person(email) ?: return false
        return task.projectId?.let { reach.reaches(person, it) } ?: isPortalUser(person)
    }

    private fun reachesTaskProject(
        email: String,
        task: DeliveryTask,
    ): Boolean = task.projectId?.let { reach.reaches(email, it) } ?: true

    /**
     * The card's two answers for a list row: the owner ([ownerOf]) and the email whose token the GitHub work will
     * actually use (the owner when they saved one, else null for the bot). A failed lookup is logged and answered as no
     * owner, so one row never fails the list.
     */
    fun ownersOf(task: DeliveryTask): GitHubOwners {
        val owner =
            try {
                ownerOf(task)
            } catch (e: Exception) {
                logger.warn(e) { "Could not look up the GitHub owner of ${task.issueKey}: ${e.message}" }
                null
            }
        return GitHubOwners(owner = owner, tokenOwner = owner?.takeIf { hasToken(it, task) })
    }

    /**
     * What a phase started now would authenticate to GitHub as, for the task log and the card. The shared token fails
     * silently, since the work lands under an account nobody chose (usually a real person's, whoever configured the
     * portal), so each session start states its identity and warns when it got the bot.
     */
    fun identityNote(task: DeliveryTask): GitHubIdentityNote {
        val owner = ownerOf(task)
        return when {
            owner == null ->
                GitHubIdentityNote(
                    "WARNING: this task has no owner — GitHub work runs under the shared token. " +
                        "Assign the Jira issue, or press \"Run as me\" on the card.",
                    fallbackToBot = true,
                )
            savedToken(owner, task) && hostRefusal(task) != null ->
                GitHubIdentityNote(
                    "WARNING: $owner's GitHub token is not used — ${hostRefusal(task)} — GitHub work runs under the organization's " +
                        "token instead of their account.",
                    fallbackToBot = true,
                )
            !hasToken(owner, task) ->
                GitHubIdentityNote(
                    "WARNING: $owner has no GitHub token saved for ${projectNameOf(task)} " +
                        "(My profile → GitHub tokens) — GitHub work runs under the shared token instead of their account.",
                    fallbackToBot = true,
                )
            else -> GitHubIdentityNote("GitHub work runs as $owner.", fallbackToBot = false)
        }
    }

    /** Whether [email] is a portal user at all; an owner nobody can look up could only mean the bot. */
    fun isPortalUser(email: String): Boolean = runCatching { userRepository.existsByEmail(email.trim()) }.getOrDefault(false)

    /**
     * Why this task's GitHub work would fail under its owner's token, or null. An owner with no token saved is not a
     * problem here (the shared-token fallback [identityNote] states); a token that cannot see the task's repositories
     * is, and would otherwise surface only as a 404 on the first pull request, count or push.
     */
    fun accessProblemOf(task: DeliveryTask): String? {
        val owner = ownerOf(task) ?: return null
        val token = tokenOf(owner, task) ?: return null
        val repos = task.repoTargets.map { it.repo }
        if (repos.isEmpty()) return null
        val problems = runCatching { accessProbe.unreadable(token, repos) }.getOrDefault(emptyList())
        return if (problems.isEmpty()) null else accessProbe.describe(owner, problems)
    }

    private fun person(value: String?): String? = value?.trim()?.takeIf { it.contains('@') }

    /** Whether [email]'s token is what [task]'s work runs under: saved for its project, hosts allowed. */
    private fun hasToken(
        email: String,
        task: DeliveryTask,
    ): Boolean = savedToken(email, task) && hostRefusal(task) == null

    private fun savedToken(
        email: String,
        task: DeliveryTask,
    ): Boolean = runCatching { userTokenService.hasGithubTokenFor(email, task.projectId) }.getOrDefault(false)

    private fun hostRefusal(task: DeliveryTask): String? = runCatching { personalTokenHosts?.refusalFor(task.projectId) }.getOrNull()

    private fun projectNameOf(task: DeliveryTask): String =
        runCatching { task.projectId?.let { projects.findById(it).orElse(null)?.name } }.getOrNull() ?: "this project"

    /**
     * Runs [block] with the task owner's GitHub token (saved for the task's project) in force, or unchanged when they
     * saved none. A token GitHub rejects is NOT retried under the bot, which would hide a broken personal token behind
     * work attributed to someone else; the owner fixes it (Settings → My Tokens has a Test button).
     */
    fun <T> onBehalfOfOwner(
        task: DeliveryTask,
        block: () -> T,
    ): T {
        val owner = ownerOf(task)
        val token = owner?.let { tokenOf(it, task) }
        // Author AND committer, always the same person: GitHub renders a mismatch as "X authored and Y committed". A
        // commit belongs entirely to whoever's token pushes it: the task owner when they hold one, else the portal's own
        // account. The container's git config is only a last resort (portal token unreadable).
        val identity = if (owner != null && token != null) authorFor(owner, token) else portalAuthor()
        val credentials = mutableMapOf<String, String>()
        if (owner != null && token != null) {
            credentials[IntegrationKeys.GITHUB_TOKEN] = token
            // Not a credential: whose token this is, so a failure can name them instead of a bare 404 that reads as "the PR is gone".
            credentials[GITHUB_TOKEN_OWNER] = owner
        }
        identity?.let {
            credentials[GIT_AUTHOR_NAME] = it.name
            credentials[GIT_AUTHOR_EMAIL] = it.email
            credentials[GIT_COMMITTER_NAME] = it.name
            credentials[GIT_COMMITTER_EMAIL] = it.email
        }
        if (credentials.isEmpty()) return block()
        logger.debug { "Running ${task.issueKey} GitHub work as ${owner ?: "the portal"} (commits by ${identity?.email})" }
        return CredentialResolver.withCredentials(credentials, block)
    }

    /**
     * How to author this owner's commits. GitHub links a commit to an account by the author email, which must be one
     * that account owns, and asking the token who it belongs to is the only reliable way to learn it. If that fails the
     * owner's name and email are used: the right person's name even when GitHub cannot link a profile. Only an account
     * GitHub answered is kept, as [portalAuthor] keeps it: a failed lookup is asked again the next time.
     */
    private fun authorFor(
        ownerEmail: String,
        token: String,
    ): GitAuthor {
        accountsByToken[token]?.let { return it }
        val account =
            runCatching { CredentialResolver.withCredentials(mapOf(IntegrationKeys.GITHUB_TOKEN to token)) { gitHubClient.userForToken(token) } }
                .onFailure { logger.warn { "Could not read the GitHub account of $ownerEmail: ${it.message}" } }
                .getOrNull() ?: return GitAuthor(portalNameOf(ownerEmail) ?: ownerEmail, ownerEmail)
        return GitAuthor(account.commitName, account.commitEmail).also { accountsByToken[token] = it }
    }

    /**
     * The portal account's own commit identity (the shared-token fallback), or null when the portal token is missing or
     * GitHub cannot say whose it is, in which case the container's git config applies. Cached by token.
     */
    private fun portalAuthor(): GitAuthor? {
        val token =
            runCatching {
                CredentialResolver.withoutOverride(
                    IntegrationKeys.GITHUB_TOKEN,
                ) { credentialResolver.resolve(IntegrationKeys.GITHUB_TOKEN) }
            }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return null
        accountsByToken[token]?.let { return it }
        val account =
            runCatching { gitHubClient.userForToken(token) }
                .onFailure { logger.warn { "Could not read the portal's own GitHub account: ${it.message}" } }
                .getOrNull() ?: return null
        return GitAuthor(account.commitName, account.commitEmail).also { accountsByToken[token] = it }
    }

    private fun portalNameOf(email: String): String? =
        runCatching {
            userRepository.findByEmail(email)?.let { listOfNotNull(it.firstName, it.lastName).joinToString(" ").trim() }
        }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun tokenOf(
        email: String,
        task: DeliveryTask,
    ): String? =
        runCatching { userTokenService.githubTokenFor(email, task.projectId) }
            .onFailure { logger.warn { "Could not read the GitHub token of $email: ${it.message}" } }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    companion object {
        /** Override-only keys carrying the commit author; not settings, so with no override there is nothing to fall back to. */
        const val GIT_AUTHOR_NAME = "GIT_AUTHOR_NAME"
        const val GIT_AUTHOR_EMAIL = "GIT_AUTHOR_EMAIL"
        const val GIT_COMMITTER_NAME = "GIT_COMMITTER_NAME"
        const val GIT_COMMITTER_EMAIL = "GIT_COMMITTER_EMAIL"

        /** Override-only, not a credential: the email whose GitHub token is in force on this thread. */
        const val GITHUB_TOKEN_OWNER = "GITHUB_TOKEN_OWNER"

        fun currentAuthor(): GitAuthor? {
            val name = CredentialResolver.overrideOf(GIT_AUTHOR_NAME) ?: return null
            val email = CredentialResolver.overrideOf(GIT_AUTHOR_EMAIL) ?: return null
            return GitAuthor(name, email)
        }

        /**
         * `git -c` flags pinning BOTH author and committer of a portal-side commit to the identity in force; insert
         * BEFORE the subcommand. Empty only when even the portal token was unreadable. `--author` alone is banned: it
         * renders on GitHub as "X authored and Y committed".
         */
        fun gitIdentityFlags(): Array<String> =
            currentAuthor()?.let { arrayOf("-c", "user.name=${it.name}", "-c", "user.email=${it.email}") } ?: emptyArray()

        fun currentTokenOwner(): String? = CredentialResolver.overrideOf(GITHUB_TOKEN_OWNER)

        /**
         * Runs [block] under the portal's own GitHub token even inside [onBehalfOfOwner]. For reads: approvals, CI state
         * and review comments are the same facts whoever asks, and one fine-grained PAT without organization access would
         * turn a count the whole board depends on into a 404. Writes stay under the owner's token, as they carry a name
         * on GitHub. The commit author override is left alone: a read commits nothing.
         */
        fun <T> asPortal(block: () -> T): T = CredentialResolver.withoutOverride(IntegrationKeys.GITHUB_TOKEN, block)
    }
}
