package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubAccount
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserIdentityRepository
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.ProjectScopedEntity
import com.synder.cruise.tenancy.service.ProjectReach
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** The member of a task's project behind a GitHub login: by their GitHub sign-in's numeric id, else their saved token's account. */
class GitHubPeopleTest {
    private val projectId = UUID.randomUUID()
    private val kateId = UUID.randomUUID()
    private val gitHub = Mockito.mock(GitHubClient::class.java)
    private val identities = Mockito.mock(UserIdentityRepository::class.java)
    private val users =
        Mockito.mock(UserRepository::class.java).also {
            Mockito.`when`(it.findById(kateId)).thenReturn(Optional.of(User(email = "kate@acme.example")))
        }
    private val tokens = Mockito.mock(UserProjectTokenRepository::class.java)
    private val logins = Mockito.mock(TaskPeopleLoginsService::class.java)
    private var members = setOf("kate@acme.example", "max@acme.example")
    private val people =
        GitHubPeople(
            gitHub,
            identities,
            users,
            tokens,
            logins,
            ProjectReach { email, project ->
                project == projectId &&
                    email in members
            },
        )

    private val task =
        DeliveryTask(issueKey = "ACME-142").also {
            ProjectScopedEntity::class.java
                .getDeclaredField("projectId")
                .apply { isAccessible = true }
                .set(it, projectId)
        }

    @Test
    fun `whoever signed in with the account is found by its numeric id, not by the login it showed`() {
        Mockito.`when`(gitHub.accountOf("kate-gh")).thenReturn(GitHubAccount("kate-gh", 42, null, null))
        Mockito
            .`when`(
                identities.findByProviderAndSubject(SignInProvider.GITHUB, "42"),
            ).thenReturn(UserIdentity(kateId, SignInProvider.GITHUB, "42", "old-name"))

        assertThat(people.emailOf("kate-gh", task)).isEqualTo("kate@acme.example")

        members = setOf("max@acme.example")
        assertThat(people.emailOf("kate-gh", task)).describedAs("no longer a member of the project").isNull()
    }

    @Test
    fun `else the member whose token saved for the project is that account, and nobody when none is`() {
        Mockito.`when`(tokens.emailsWithTokenFor(projectId)).thenReturn(listOf("kate@acme.example", "max@acme.example"))
        Mockito.`when`(logins.loginOf("kate@acme.example", task)).thenReturn("kate-gh")
        Mockito.`when`(logins.loginOf("max@acme.example", task)).thenReturn("Max-GH")

        assertThat(people.emailOf("max-gh", task)).isEqualTo("max@acme.example")
        assertThat(people.emailOf("ann-gh", task)).isNull()
    }
}
