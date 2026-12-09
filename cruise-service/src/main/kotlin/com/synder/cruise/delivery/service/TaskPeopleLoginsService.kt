package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.repository.UserIdentityRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.service.ProjectReach
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The GitHub logins of the people who lead a task — its owner ([TaskGitHubIdentityService.ownerOf]) and its Jira assignee — for
 * asking them to review its pull requests early ([EarlyReviewersService]).
 *
 * Cruise knows a person's GitHub account in two ways: the personal token their work in the task's project runs under —
 * the one they saved for the project — whose account GitHub names (`GET /user`), and their GitHub sign-in, whose link keeps the login it had then. A person with neither is not on GitHub
 * as far as Cruise can tell, and is left out without a word: that is the ordinary case for somebody who never needed it.
 */
@Service
class TaskPeopleLoginsService(
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val reach: ProjectReach,
    private val userTokenService: UserTokenService,
    private val userRepository: UserRepository,
    private val userIdentityRepository: UserIdentityRepository,
    private val gitHubClient: GitHubClient,
) {
    /**
     * Token → its account's login, so a monitor pass does not cost a `GET /user` per person. Keyed by the token itself, as
     * [TaskGitHubIdentityService] keys its commit authors: a rotated token is a new key.
     */
    private val loginsByToken = ConcurrentHashMap<String, String>()

    /** The logins of [task]'s people, owner first; each person once, and only those Cruise knows a login for. */
    fun loginsOf(task: DeliveryTask): List<String> =
        peopleOf(task)
            .mapNotNull { loginOf(it, task) }
            .distinctBy { it.lowercase() }

    /**
     * The owner, then the Jira assignee when that is somebody else who reaches the task's project — the same membership
     * rule the owner passes, so nobody outside the project is looked up.
     */
    private fun peopleOf(task: DeliveryTask): List<String> {
        val owner = taskGitHubIdentityService.ownerOf(task)
        val assignee =
            task.assigneeEmail
                ?.trim()
                ?.takeIf { it.contains('@') && !it.equals(owner, ignoreCase = true) }
                ?.takeIf { email -> task.projectId?.let { reach.reaches(email, it) } ?: true }
        return listOfNotNull(owner, assignee)
    }

    /** [email]'s GitHub login as [task]'s project knows it: its saved token's account, else its GitHub sign-in's login. */
    fun loginOf(
        email: String,
        task: DeliveryTask,
    ): String? = tokenLogin(email, task) ?: signInLogin(email)

    /** The login of the GitHub token [email]'s work in [task]'s project runs under: the one they saved for the project. */
    private fun tokenLogin(
        email: String,
        task: DeliveryTask,
    ): String? {
        val token =
            runCatching { userTokenService.githubTokenFor(email, task.projectId) }
                .onFailure { logger.warn { "Could not read the GitHub token of $email: ${it.message}" } }
                .getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return null
        loginsByToken[token]?.let { return it }
        // Under the person's own token, as TaskGitHubIdentityService reads a commit author: the question is whose token it is.
        val login =
            runCatching { CredentialResolver.withCredentials(mapOf(IntegrationKeys.GITHUB_TOKEN to token)) { gitHubClient.userForToken(token) } }
                .onFailure { logger.warn { "Could not read the GitHub account of $email: ${it.message}" } }
                .getOrNull()
                ?.login ?: return null
        loginsByToken[token] = login
        return login
    }

    private fun signInLogin(email: String): String? =
        runCatching {
            val user = userRepository.findByEmail(email) ?: return null
            userIdentityRepository.findByUserIdAndProvider(user.id!!, SignInProvider.GITHUB)?.name
        }.onFailure { logger.warn { "Could not read the GitHub sign-in of $email: ${it.message}" } }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
}
