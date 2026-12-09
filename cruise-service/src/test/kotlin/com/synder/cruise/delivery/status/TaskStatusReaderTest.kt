package com.synder.cruise.delivery.status

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** A task's status as Cruise says it: from its phase, its pull requests, its stops and its question — nothing made up. */
class TaskStatusReaderTest {
    private val settings =
        Mockito.mock(DeliverySettingsResolver::class.java).also {
            Mockito.`when`(it.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        }
    private val flags = Mockito.mock(NeedsHumanFlagsService::class.java)
    private val rounds = Mockito.mock(ReviewRoundLimit::class.java)
    private val conflicts = Mockito.mock(ResearchConflictRepository::class.java)
    private val links = PortalLinks("https://cruise.example") { null }
    private val jira =
        Mockito
            .mock(
                JiraClient::class.java,
            ).also { Mockito.`when`(it.browseBaseUrl()).thenReturn("https://acme.atlassian.net/browse") }
    private val reader = TaskStatusReader(settings, flags, rounds, conflicts, links, jira, portalUsers("dev@acme.example"))

    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        tracker: TaskTracker = TaskTracker.JIRA,
    ): DeliveryTask =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo", operatorEmail = "dev@acme.example", tracker = tracker).also {
            it.phase = phase
            it.phaseStatus = status
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }

    private fun withPr(task: DeliveryTask): DeliveryTask =
        task.also {
            it.repoTargets +=
                DeliveryRepoTarget(taskId = it.id!!, repo = "core", branch = "feature/ACME-142").apply {
                    prUrl = "https://github.com/acme/core/pull/8120"
                    approvalCount = 1
                    prReviewRounds = 3
                    prCiState = "SUCCESS"
                    prState = "OPEN"
                }
            Mockito.`when`(rounds.allowed(it.id!!, "core", 8120)).thenReturn(10)
        }

    @Test
    fun `a task in Review says its pull request, that reviewers approve it in GitHub, and what comes next`() {
        val task = withPr(task(DeliveryPhase.REVIEW)).also { it.assignee = "Kate Lee" }

        val status = reader.of(task)

        assertThat(status.state).isEqualTo(TaskState.WAITING)
        assertThat(status.pullRequests)
            .containsExactly(PullRequestLine("core", 8120, "https://github.com/acme/core/pull/8120", 1, 2, 3, 10, "SUCCESS", "open", false))
        assertThat(status.waitingOn).isEqualTo("reviewers, who approve the pull request in GitHub")
        assertThat(status.next).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(status.cruiseUrl).isEqualTo(links.taskUrl(null, "ACME-142"))
        assertThat(status.jiraUrl).isEqualTo("https://acme.atlassian.net/browse/ACME-142")
    }

    @Test
    fun `with its approvals in, Review waits on whoever leads the task to approve it in Cruise`() {
        val task = withPr(task(DeliveryPhase.REVIEW)).also { it.repoTargets.single().approvalCount = 2 }

        assertThat(reader.of(task).waitingOn).isEqualTo("dev@acme.example, who approves Review in Cruise")
    }

    @Test
    fun `a task Cruise stopped says why, and that a person decides how it goes on`() {
        val task = task(DeliveryPhase.REVIEW).also { it.assignee = "Kate Lee" }
        Mockito.`when`(flags.open(task.id!!)).thenReturn(
            listOf(NeedsHumanFlag(task.id!!, NeedsHumanReason.PR_GROWTH, "core #8120 grew from 3 files to 7.", "the PR growth guard")),
        )

        val status = reader.of(task)

        assertThat(status.state).isEqualTo(TaskState.STOPPED)
        assertThat(status.stops).containsExactly("The pull request grew past its plan: core #8120 grew from 3 files to 7.")
        assertThat(status.waitingOn).isEqualTo("Kate Lee lets Cruise go on or takes the task over, on its page in Cruise")
    }

    @Test
    fun `the QA agent's open question is said, and the task waits on its answer`() {
        val task = task(DeliveryPhase.TESTING)
        task.qaAgentResolution = QaVerdict.NEED_CLARIFICATION
        task.qaClarifications += QaClarification(task.id!!, DeliveryPhase.TESTING, 1, "Account currency or company currency?", Instant.now())

        val status = reader.of(task)

        assertThat(status.question).isEqualTo("The QA agent asks: Account currency or company currency?")
        assertThat(status.waitingOn).isEqualTo("an answer to the question above")
    }

    @Test
    fun `a running phase waits on nobody, and a done task has no next phase`() {
        assertThat(reader.of(task(DeliveryPhase.PLAN, PhaseStatus.RUNNING)).let { it.state to it.waitingOn }).isEqualTo(TaskState.WORKING to null)
        val done = reader.of(task(DeliveryPhase.DONE, PhaseStatus.COMPLETED))
        assertThat(done.state).isEqualTo(TaskState.DONE)
        assertThat(done.waitingOn).isNull()
        assertThat(done.next).isNull()
    }

    @Test
    fun `a task with no Jira issue has no Jira link`() {
        assertThat(reader.of(task(DeliveryPhase.PLAN, tracker = TaskTracker.NONE)).jiraUrl).isNull()
    }
}
