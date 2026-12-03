package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/**
 * A list's GitHub owners, read for all of its tasks at once with the rules one card reads them by
 * ([TaskGitHubIdentityService.ownersOf]): the first candidate who reaches the project owns the task, and works under their
 * own token only when they saved one for the project and its GitHub addresses may have it.
 */
class TaskOwnersReaderTest {
    private val members = mock(OrgMemberRepository::class.java)
    private val tokens = mock(UserProjectTokenRepository::class.java)
    private val hosts = mock(PersonalTokenHosts::class.java)
    private val reader = TaskOwnersReader(members, tokens, hosts)
    private val project = UUID.randomUUID()

    private fun task(
        operator: String? = null,
        startedBy: String? = null,
        assignee: String? = null,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", operatorEmail = operator, startedBy = startedBy, assigneeEmail = assignee)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        task.projectId = project
        return task
    }

    @Test
    fun `each task's owner is its first candidate who reaches the project, asked once for the whole list`() {
        val claimed = task(operator = "ann@acme.example", startedBy = "bob@acme.example")
        val leftTheProject = task(operator = " Carl@acme.example ", startedBy = "bob@acme.example")
        val synced = task(startedBy = "jira-sync", assignee = "dora@acme.example")
        val nobody = task(startedBy = "jira-sync")
        `when`(members.reachingProject(listOf("ann@acme.example", "bob@acme.example", "carl@acme.example", "dora@acme.example"), project))
            .thenReturn(listOf("ann@acme.example", "bob@acme.example", "dora@acme.example"))
        `when`(tokens.emailsWithToken(listOf("ann@acme.example", "bob@acme.example", "dora@acme.example"), project))
            .thenReturn(listOf("ann@acme.example", "dora@acme.example"))

        val owners = reader.ownersOf(listOf(claimed, leftTheProject, synced, nobody))

        assertThat(owners[claimed.id]).isEqualTo(GitHubOwners("ann@acme.example", "ann@acme.example"))
        assertThat(owners[leftTheProject.id]).isEqualTo(GitHubOwners("bob@acme.example", null))
        assertThat(owners[synced.id]).isEqualTo(GitHubOwners("dora@acme.example", "dora@acme.example"))
        assertThat(owners[nobody.id]).isEqualTo(GitHubOwners(null, null))
        verify(members, times(1)).reachingProject(listOf("ann@acme.example", "bob@acme.example", "carl@acme.example", "dora@acme.example"), project)
        verify(tokens, times(1)).emailsWithToken(listOf("ann@acme.example", "bob@acme.example", "dora@acme.example"), project)
    }

    /** A project whose GitHub addresses a person's token may not reach runs everybody's work under its own token. */
    @Test
    fun `nobody's own token is used where the project's GitHub addresses may not have it`() {
        val claimed = task(operator = "ann@acme.example")
        `when`(members.reachingProject(listOf("ann@acme.example"), project)).thenReturn(listOf("ann@acme.example"))
        `when`(hosts.refusalFor(project)).thenReturn("its API is at git.acme.example, not a GitHub host")

        assertThat(reader.ownersOf(listOf(claimed))[claimed.id]).isEqualTo(GitHubOwners("ann@acme.example", null))
        verifyNoInteractions(tokens)
    }

    /** A failed read leaves the list without owners rather than failing it. */
    @Test
    fun `a failed read answers no owners`() {
        val claimed = task(operator = "ann@acme.example")
        `when`(members.reachingProject(listOf("ann@acme.example"), project)).thenThrow(IllegalStateException("database down"))

        assertThat(reader.ownersOf(listOf(claimed))).isEmpty()
    }

    @Test
    fun `a list with no candidate asks nothing`() {
        assertThat(reader.ownersOf(listOf(task(startedBy = "jira-sync")))).hasSize(1)
        assertThat(reader.ownersOf(emptyList())).isEmpty()
        verifyNoInteractions(members, tokens)
    }
}
