package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OwnedFieldsTest {
    private val fields =
        OwnedFields(
            taskFields = listOf(DeliveryTask::jiraStatus, DeliveryTask::jiraTransitionError),
            targetFields = listOf(DeliveryRepoTarget::prUrl, DeliveryRepoTarget::reviewMonitorActive),
        )

    private fun copy(vararg repos: String): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", jiraStatus = "In Progress")
        repos.forEach { task.repoTargets.add(DeliveryRepoTarget(taskId = UUID(0, 1), repo = it, branch = "b")) }
        return task
    }

    @Test
    fun `only the owned fields the work changed are written, and somebody else's change to the rest stands`() {
        val worked = copy("backend", "listener")
        val fresh = copy("backend", "listener")
        val captured = fields.capture(worked)
        // The work: a Jira move, and a pull request on backend.
        worked.jiraStatus = "Ready for Review"
        worked.repoTargets[0].prUrl = "https://github.com/o/backend/pull/1"
        worked.repoTargets[0].reviewMonitorActive = true
        // Meanwhile, on the task as it is: an owned field the work did not change, and a field nobody here owns.
        fresh.jiraTransitionError = "Jira refused"
        fresh.repoTargets[1].reviewMonitorActive = true
        fresh.phaseStatus = PhaseStatus.FAILED

        captured.applyChanges(worked, fresh)

        assertThat(fresh.jiraStatus).isEqualTo("Ready for Review")
        assertThat(fresh.repoTargets[0].prUrl).isEqualTo("https://github.com/o/backend/pull/1")
        assertThat(fresh.repoTargets[0].reviewMonitorActive).isTrue()
        assertThat(fresh.jiraTransitionError).isEqualTo("Jira refused")
        assertThat(fresh.repoTargets[1].reviewMonitorActive).isTrue()
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
    }

    @Test
    fun `whether there is anything to write at all`() {
        val worked = copy("backend")
        val captured = fields.capture(worked)
        assertThat(captured.anyChangeIn(worked)).isFalse()

        worked.phaseStatus = PhaseStatus.RUNNING
        assertThat(captured.anyChangeIn(worked)).describedAs("a field nobody here owns").isFalse()

        worked.repoTargets[0].reviewMonitorActive = true
        assertThat(captured.anyChangeIn(worked)).isTrue()
    }

    @Test
    fun `a value set back to null counts as a change`() {
        val worked = copy("backend").apply { repoTargets[0].prUrl = "https://github.com/o/backend/pull/1" }
        val fresh = copy("backend").apply { repoTargets[0].prUrl = "https://github.com/o/backend/pull/1" }
        val captured = fields.capture(worked)
        worked.repoTargets[0].prUrl = null

        captured.applyChanges(worked, fresh)

        assertThat(fresh.repoTargets[0].prUrl).isNull()
    }

    /** What the review monitor writes about a repository it read about one pull request, so its targets are keyed by both. */
    @Test
    fun `targets keyed by their pull request too get nothing once theirs was replaced meanwhile`() {
        val byPullRequest =
            OwnedFields(
                taskFields = emptyList(),
                targetFields = listOf(DeliveryRepoTarget::approvalCount),
                targetKey = { it.repo to it.prUrl },
            )
        val worked = copy("backend", "listener").apply { repoTargets.forEach { it.prUrl = "https://github.com/o/${it.repo}/pull/1" } }
        val fresh = copy("backend", "listener").apply { repoTargets.forEach { it.prUrl = "https://github.com/o/${it.repo}/pull/1" } }
        // A hand-over gave backend a new pull request while the work read the old one.
        fresh.repoTargets[0].prUrl = "https://github.com/o/backend/pull/2"
        val captured = byPullRequest.capture(worked)
        worked.repoTargets.forEach { it.approvalCount = 2 }

        captured.applyChanges(worked, fresh)

        assertThat(fresh.repoTargets.map { it.repo to it.approvalCount }).containsExactly("backend" to 0, "listener" to 2)
    }

    @Test
    fun `targets are matched by repository, and one the task no longer has is skipped`() {
        val worked = copy("backend", "listener")
        val fresh = copy("listener")
        val captured = fields.capture(worked)
        worked.repoTargets.forEach { it.prUrl = "https://github.com/o/${it.repo}/pull/2" }

        captured.applyChanges(worked, fresh)

        assertThat(fresh.repoTargets.map { it.repo to it.prUrl }).containsExactly("listener" to "https://github.com/o/listener/pull/2")
    }
}
