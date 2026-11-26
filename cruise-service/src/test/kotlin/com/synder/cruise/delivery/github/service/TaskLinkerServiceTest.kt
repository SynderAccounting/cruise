package com.synder.cruise.delivery.github.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.github.TrackerRefs
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRejectionRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * One piece of work, one task (ACME-1460): which references link and which only mention, and what the intake does with
 * the tasks they name.
 */
class TaskLinkerServiceTest {
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val links = mock(TaskLinkRepository::class.java)
    private val rejections = mock(TaskLinkRejectionRepository::class.java)
    private val linker = TaskLinkerService(tasks, links, rejections)

    private fun task(
        key: String,
        tracker: TaskTracker,
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
    ): DeliveryTask =
        DeliveryTask(issueKey = key, summary = key, tracker = tracker, phase = phase).also { task ->
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(task, UUID.randomUUID())
            `when`(tasks.findById(task.id!!)).thenReturn(Optional.of(task))
        }

    private fun linkOf(
        task: DeliveryTask,
        provider: LinkProvider,
        id: String,
    ) {
        `when`(links.findByProviderAndExternalId(provider, id)).thenReturn(TaskLink(taskId = task.id!!, provider = provider, externalId = id))
    }

    @Test
    fun `a GitHub issue links on the Jira key in its title or a Jira address, and only mentions a key in its text`() {
        val refs =
            TrackerRefs.inGitHubIssue(
                title = "ACME-1502: round totals",
                body = "See https://acme.atlassian.net/browse/ACME-1503 and, like ACME-1400, issue #12. Not ACME-15020x or XSET-1.",
                jiraKey = "ACME",
            )

        assertThat(refs.jira).containsExactlyInAnyOrder("ACME-1502", "ACME-1503")
        assertThat(refs.weak).contains("ACME-1400", "#12")
        assertThat(refs.weak).doesNotContain("ACME-1502", "ACME-1503")
    }

    @Test
    fun `a project with no Jira project takes no Jira reference from a GitHub issue`() {
        val refs = TrackerRefs.inGitHubIssue(title = "ACME-1502 again", body = null, jiraKey = null)

        assertThat(refs.jira).isEmpty()
        assertThat(refs.none).isTrue()
    }

    @Test
    fun `a Jira issue links on the GitHub issues its text and Web links name`() {
        val refs =
            TrackerRefs.inJiraIssue(
                description = "Reported in acme/core#123; also https://github.com/acme/web/issues/9#issuecomment-1",
                remoteLinks = listOf("https://github.com/acme/core/issues/123", "https://figma.com/file/x"),
            )

        assertThat(refs.github).containsExactlyInAnyOrder(GitHubIssueRef("acme", "core", 123), GitHubIssueRef("acme", "web", 9))
        assertThat(refs.jira).isEmpty()
    }

    @Test
    fun `nothing named is a new task, one task is a link, several are for a person`() {
        val jiraTask = task("ACME-1502", TaskTracker.JIRA)
        `when`(tasks.findByIssueKey("ACME-1502")).thenReturn(jiraTask)
        val gitHubTask = task("WEB-13", TaskTracker.GITHUB)
        linkOf(gitHubTask, LinkProvider.GITHUB, "acme/core#123")

        assertThat(linker.decide(LinkProvider.GITHUB, "acme/core#200", TrackerRefs())).isEqualTo(TaskLinkerService.Decision.New)
        assertThat(linker.decide(LinkProvider.GITHUB, "acme/core#200", TrackerRefs(jira = setOf("ACME-1502"))))
            .isEqualTo(TaskLinkerService.Decision.Link(jiraTask))
        assertThat(linker.decide(LinkProvider.JIRA, "ACME-1600", TrackerRefs(github = setOf(GitHubIssueRef("acme", "core", 123)))))
            .isEqualTo(TaskLinkerService.Decision.Link(gitHubTask))
        val many =
            linker.decide(
                LinkProvider.GITHUB,
                "acme/core#200",
                TrackerRefs(jira = setOf("ACME-1502"), github = setOf(GitHubIssueRef("acme", "core", 123))),
            )
        assertThat((many as TaskLinkerService.Decision.Many).tasks).containsExactlyInAnyOrder(jiraTask, gitHubTask)
    }

    @Test
    fun `a Jira key that is a further link of a GitHub task names that task`() {
        val gitHubTask = task("WEB-13", TaskTracker.GITHUB)
        linkOf(gitHubTask, LinkProvider.JIRA, "ACME-1700")

        assertThat(linker.decide(LinkProvider.GITHUB, "acme/core#300", TrackerRefs(jira = setOf("ACME-1700"))))
            .isEqualTo(TaskLinkerService.Decision.Link(gitHubTask))
    }

    @Test
    fun `a finished task and a task a person said is different work are not linked to`() {
        val done = task("ACME-1502", TaskTracker.JIRA, DeliveryPhase.DONE)
        `when`(tasks.findByIssueKey("ACME-1502")).thenReturn(done)
        val rejected = task("ACME-1503", TaskTracker.JIRA)
        `when`(tasks.findByIssueKey("ACME-1503")).thenReturn(rejected)
        `when`(rejections.existsByTaskIdAndProviderAndExternalId(rejected.id!!, LinkProvider.GITHUB, "acme/core#200")).thenReturn(true)

        assertThat(linker.decide(LinkProvider.GITHUB, "acme/core#200", TrackerRefs(jira = setOf("ACME-1502", "ACME-1503"))))
            .isEqualTo(TaskLinkerService.Decision.New)
    }

    @Test
    fun `a task made in Cruise with the key a Jira key would have is no Jira task`() {
        val cruiseTask = task("ACME-1502", TaskTracker.NONE)
        `when`(tasks.findByIssueKey("ACME-1502")).thenReturn(cruiseTask)

        assertThat(
            linker.decide(LinkProvider.GITHUB, "acme/core#200", TrackerRefs(jira = setOf("ACME-1502"))),
        ).isEqualTo(TaskLinkerService.Decision.New)
    }
}
