package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReview
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** Ready for Review once the review bots are done — or waited for long enough — and only from a status Cruise left. */
class ReviewBotsDoneTest {
    private val start = Instant.parse("2026-12-09T10:00:00Z")
    private val settings =
        Mockito.mock(DeliverySettingsResolver::class.java).also {
            Mockito.`when`(it.jiraStatus(JiraStep.REVIEW_BOTS_DONE)).thenReturn("Ready for Review")
            Mockito.`when`(it.jiraStatus(JiraStep.WORK_START)).thenReturn("In Progress")
            Mockito.`when`(it.botLogins()).thenReturn(setOf("coderabbitai", "copilot"))
            Mockito.`when`(it.getInt(DeliverySettingKeys.REVIEW_BOTS_WAIT_MINUTES, ReviewBotsDone.DEFAULT_WAIT_MINUTES)).thenReturn(120)
        }
    private val gitHub = Mockito.mock(GitHubClient::class.java)
    private val moved = mutableListOf<JiraStep>()
    private val taskJiraStatusService: TaskJiraStatusService =
        Mockito.mock(TaskJiraStatusService::class.java) { call ->
            if (call.method.name == "moveTo" && call.arguments[1] is JiraStep) {
                moved += call.arguments[1] as JiraStep
                true
            } else {
                false
            }
        }
    private val taskLog = taskLogSpy()
    private val check = ReviewBotsDone(settings, gitHub, taskJiraStatusService, taskLog)

    private fun task(jiraStatus: String? = "In Progress"): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task =
            DeliveryTask(issueKey = "ACME-142", summary = "Refund memo").also {
                BaseEntity::class.java
                    .getDeclaredField("id")
                    .apply { isAccessible = true }
                    .set(it, UUID.randomUUID())
                it.phase = DeliveryPhase.REVIEW
                it.jiraStatus = jiraStatus
                it.phaseTimings += DeliveryPhaseTiming(taskId = it.id!!, phase = DeliveryPhase.REVIEW, startedAt = start)
            }
        val target =
            DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "feature/ACME-142").apply {
                prUrl = "https://github.com/acme/core/pull/7"
                earlyReviewersRequested = "dev-kate, coderabbitai, copilot"
            }
        return task to target
    }

    private fun reviewedBy(vararg logins: String) =
        Mockito.`when`(gitHub.getPrReviews("acme", "core", 7)).thenReturn(logins.map { GitHubReview("COMMENTED", it) })

    @Test
    fun `once every bot asked has reviewed and Cruise owes no answer, the issue is ready for review`() {
        val (task, target) = task()
        reviewedBy("coderabbitai[bot]", "copilot[bot]")

        check.check(task, "acme", listOf(target), owed = false, now = start.plus(Duration.ofMinutes(15)))

        assertThat(moved).containsExactly(JiraStep.REVIEW_BOTS_DONE)
        assertThat(taskLog.textAppendedTo(task)).contains("the review bots reviewed the pull requests and Cruise answered them")
    }

    @Test
    fun `a bot yet to review, or an answer Cruise still owes, holds it — until the wait is over, which the log says`() {
        val (task, target) = task()
        reviewedBy("coderabbitai[bot]")

        check.check(task, "acme", listOf(target), owed = false, now = start.plus(Duration.ofMinutes(30)))
        reviewedBy("coderabbitai[bot]", "copilot[bot]")
        check.check(task, "acme", listOf(target), owed = true, now = start.plus(Duration.ofMinutes(60)))
        assertThat(moved).isEmpty()

        reviewedBy("coderabbitai[bot]")
        check.check(task, "acme", listOf(target), owed = false, now = start.plus(Duration.ofMinutes(121)))
        assertThat(moved).containsExactly(JiraStep.REVIEW_BOTS_DONE)
        assertThat(taskLog.textAppendedTo(task)).contains("waited 120 min for the review bots; not reviewed yet: core: copilot")
    }

    @Test
    fun `with Review's start not recorded the bots are not waited for, rather than forever`() {
        val (task, target) = task()
        task.phaseTimings.clear()
        reviewedBy()

        check.check(task, "acme", listOf(target), owed = false, now = start)

        assertThat(moved).containsExactly(JiraStep.REVIEW_BOTS_DONE)
        assertThat(taskLog.textAppendedTo(task)).contains("Review's start is not recorded, so the review bots were not waited for")
    }

    @Test
    fun `a status a person chose, or the one the moment names already, stays`() {
        val (byPerson, target) = task(jiraStatus = "In Review")
        val (already, sameTarget) = task(jiraStatus = "Ready for Review")
        reviewedBy("coderabbitai[bot]", "copilot[bot]")

        check.check(byPerson, "acme", listOf(target), owed = false, now = start.plus(Duration.ofMinutes(500)))
        check.check(already, "acme", listOf(sameTarget), owed = false, now = start.plus(Duration.ofMinutes(500)))

        assertThat(moved).isEmpty()
    }

    @Test
    fun `with no status named for the moment, nothing is read or moved`() {
        Mockito.`when`(settings.jiraStatus(JiraStep.REVIEW_BOTS_DONE)).thenReturn(null)
        val (task, target) = task()

        check.check(task, "acme", listOf(target), owed = false, now = start.plus(Duration.ofMinutes(500)))

        assertThat(moved).isEmpty()
        Mockito.verifyNoInteractions(gitHub)
    }
}
