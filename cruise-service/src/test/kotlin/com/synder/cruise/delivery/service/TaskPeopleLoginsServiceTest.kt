package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubAccount
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserIdentityRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.service.ProjectReach
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskPeopleLoginsServiceTest {
    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var users: UserRepository

    @Mock lateinit var identities: UserIdentityRepository

    @Mock lateinit var gitHubClient: GitHubClient

    private val project = UUID.randomUUID()

    /** Who reaches [project]: everyone but the addresses a test shuts out. */
    private val outsiders = mutableSetOf<String>()

    private lateinit var taskPeopleLoginsService: TaskPeopleLoginsService

    @BeforeEach
    fun setUp() {
        taskPeopleLoginsService =
            TaskPeopleLoginsService(
                // The owner rule itself, over nobody's tokens — the owner's lookup here is TaskPeopleLoginsService' own.
                taskGitHubIdentityService = noPersonalTokens(),
                reach = ProjectReach { email, _ -> email !in outsiders },
                userTokenService = userTokenService,
                userRepository = users,
                userIdentityRepository = identities,
                gitHubClient = gitHubClient,
            )
    }

    private fun task(
        owner: String? = null,
        assignee: String? = null,
    ): DeliveryTask =
        DeliveryTask(issueKey = "ACME-1").apply {
            operatorEmail = owner
            assigneeEmail = assignee
            projectId = project
        }

    private fun withToken(
        email: String,
        token: String,
        login: String,
    ) {
        `when`(userTokenService.githubTokenFor(ArgumentMatchers.eq(email) ?: email, ArgumentMatchers.any())).thenReturn(token)
        `when`(gitHubClient.userForToken(token)).thenReturn(GitHubAccount(login = login, id = 1, name = null, email = null))
    }

    private fun withGitHubSignIn(
        email: String,
        login: String,
    ) {
        val user = User(email = email)
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(user, id)
        `when`(users.findByEmail(email)).thenReturn(user)
        `when`(identities.findByUserIdAndProvider(id, SignInProvider.GITHUB))
            .thenReturn(UserIdentity(userId = id, provider = SignInProvider.GITHUB, subject = "42", name = login))
    }

    @Test
    fun `the owner's personal token names their login`() {
        withToken("alice@x.com", "tok-a", "alice-gh")

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))).containsExactly("alice-gh")
    }

    /** The login is that of the token the person's work in the task's project runs under. */
    @Test
    fun `the token saved for the task's project names the login`() {
        `when`(
            userTokenService.githubTokenFor(ArgumentMatchers.eq("alice@x.com") ?: "", ArgumentMatchers.eq(project) ?: project),
        ).thenReturn("tok-project")
        `when`(gitHubClient.userForToken("tok-project")).thenReturn(GitHubAccount(login = "alice-client", id = 2, name = null, email = null))

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))).containsExactly("alice-client")
    }

    @Test
    fun `with no token the GitHub sign-in names it`() {
        withGitHubSignIn("alice@x.com", "alice-signed-in")

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))).containsExactly("alice-signed-in")
    }

    @Test
    fun `a person Cruise knows no GitHub account of is left out`() {
        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))).isEmpty()
    }

    @Test
    fun `owner first, then the Jira assignee`() {
        withToken("alice@x.com", "tok-a", "alice-gh")
        withGitHubSignIn("bob@x.com", "bob-gh")

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com", assignee = "bob@x.com"))).containsExactly("alice-gh", "bob-gh")
    }

    @Test
    fun `an assignee who is the owner is asked once`() {
        withToken("alice@x.com", "tok-a", "alice-gh")

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com", assignee = "ALICE@x.com"))).containsExactly("alice-gh")
    }

    @Test
    fun `an assignee who does not reach the project is not looked up`() {
        withToken("alice@x.com", "tok-a", "alice-gh")
        withToken("eve@other.com", "tok-e", "eve-gh")
        outsiders += "eve@other.com"

        assertThat(taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com", assignee = "eve@other.com"))).containsExactly("alice-gh")
    }

    @Test
    fun `a token's login is asked of GitHub once`() {
        withToken("alice@x.com", "tok-a", "alice-gh")

        taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))
        taskPeopleLoginsService.loginsOf(task(owner = "alice@x.com"))

        verify(gitHubClient, times(1)).userForToken("tok-a")
    }
}
