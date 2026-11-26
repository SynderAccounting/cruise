package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.ProjectReach
import org.mockito.Mockito

/**
 * A real [TaskGitHubIdentityService] over an empty token store, for tests that only care about the work itself.
 *
 * Deliberately not a mock: `onBehalfOfOwner` takes the block to run, and a mock would return null instead of
 * running it — every wrapped operation would silently stop happening. With nobody holding a personal token
 * the real one calls the block directly, which is exactly the pre-existing behaviour these tests assert.
 */
internal fun noPersonalTokens(): TaskGitHubIdentityService = portalUsers()

/** Membership is not what these helpers' tests are about: every owner reaches every project. */
internal val everyoneReaches = ProjectReach { _, _ -> true }

/**
 * The same thing over a user store that knows [emails] exist — for the hand-over rule, which refuses to give
 * a task to somebody who has no portal account (and therefore could never hold a token). Still no tokens.
 */
internal fun portalUsers(vararg emails: String): TaskGitHubIdentityService = portalUsersReaching(null, *emails)

/** [portalUsers] where only [reaching] work in any project — every one of them when null. */
internal fun portalUsersReaching(
    reaching: Set<String>?,
    vararg emails: String,
): TaskGitHubIdentityService {
    val users = Mockito.mock(UserRepository::class.java)
    emails.forEach { Mockito.`when`(users.existsByEmail(it)).thenReturn(true) }
    return TaskGitHubIdentityService(
        Mockito.mock(UserTokenService::class.java),
        users,
        Mockito.mock(GitHubClient::class.java),
        Mockito.mock(GitHubAccessProbe::class.java),
        // Unstubbed: the portal token resolves to null, so no portal identity override is in force —
        // the pre-existing behaviour the tests over this helper assert.
        Mockito.mock(CredentialResolver::class.java),
        reaching?.let { who -> ProjectReach { email, _ -> email in who } } ?: everyoneReaches,
        Mockito.mock(ProjectRepository::class.java),
    )
}

/**
 * A [TaskGitHubIdentityService] where [email] really holds [token], so `onBehalfOfOwner` puts a token override in
 * force — for the tests that assert WHICH identity a write ran under, rather than only that it ran. With
 * [portalUsers] nobody has a token, so every such test would pass whether the wrap were there or not.
 */
internal fun ownerWithGithubToken(
    email: String,
    token: String,
): TaskGitHubIdentityService {
    val users = Mockito.mock(UserRepository::class.java)
    val tokens = Mockito.mock(UserTokenService::class.java)
    // Lenient: which of these the code asks depends on the path under test — `onBehalfOfOwner` needs only the
    // credentials, while `identityNote` and `ownersOf` ask the cheap questions instead. A caller that
    // exercises one of them must not fail strict-stub checks over the other.
    Mockito.lenient().`when`(users.existsByEmail(email)).thenReturn(true)
    // In whatever project the task is: the token is theirs for it, the project's own or the account's.
    Mockito.lenient().`when`(tokens.hasGithubTokenFor(Mockito.eq(email) ?: email, Mockito.any())).thenReturn(true)
    Mockito.lenient().`when`(tokens.githubTokenFor(Mockito.eq(email) ?: email, Mockito.any())).thenReturn(token)
    return TaskGitHubIdentityService(
        tokens,
        users,
        Mockito.mock(GitHubClient::class.java),
        Mockito.mock(GitHubAccessProbe::class.java),
        Mockito.mock(CredentialResolver::class.java),
        everyoneReaches,
        Mockito.mock(ProjectRepository::class.java),
    )
}

/**
 * A real [TaskGitHubTroubleService] for tests that only care about the work itself.
 *
 * Deliberately not a mock: recording a credential problem MUTATES the task (that is the whole point — the
 * card reads it, and a failed phase stops on it), and a mock would leave the task untouched while the code
 * under test believed it had reported the failure. Pass the test's own [taskLog] to see the line it writes.
 */
internal fun troubleRecorder(
    tasks: DeliveryTaskRepository = Mockito.mock(DeliveryTaskRepository::class.java),
    taskLog: TaskLog = taskLogSpy(tasks),
): TaskGitHubTroubleService = TaskGitHubTroubleService(taskWriter(tasks), taskLog)
