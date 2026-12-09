package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.repository.UserIdentityRepository
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.service.ProjectReach
import org.springframework.stereotype.Component

/**
 * The Cruise person behind a GitHub login, among the members of a task's project: the one who signed in with that GitHub
 * account — matched by its numeric id, which a rename does not change, never by the login it was shown with — else the one whose
 * token saved for the project is that account's ([TaskPeopleLoginsService.loginOf]). Nobody when neither is.
 */
@Component
class GitHubPeople(
    private val gitHubClient: GitHubClient,
    private val identities: UserIdentityRepository,
    private val users: UserRepository,
    private val tokens: UserProjectTokenRepository,
    private val taskPeopleLoginsService: TaskPeopleLoginsService,
    private val reach: ProjectReach,
) {
    /** The email of the member of [task]'s project whose GitHub account [login] is; null when there is none. */
    fun emailOf(
        login: String,
        task: DeliveryTask,
    ): String? {
        val projectId = task.projectId ?: return null
        val signedIn =
            TaskGitHubIdentityService
                .asPortal { gitHubClient.accountOf(login) }
                ?.id
                ?.let { identities.findByProviderAndSubject(SignInProvider.GITHUB, it.toString()) }
                ?.let { users.findById(it.userId).orElse(null)?.email }
                ?.takeIf { reach.reaches(it, projectId) }
        return signedIn ?: tokens.emailsWithTokenFor(projectId).firstOrNull { email ->
            reach.reaches(email, projectId) && taskPeopleLoginsService.loginOf(email, task)?.let { ReviewLogins.same(it, login) } == true
        }
    }
}
