package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubClient
import java.time.Duration
import java.time.Instant
import org.springframework.stereotype.Component

/**
 * The moment a task in Review is through with its review bots ([JiraStep.REVIEW_BOTS_DONE]): every bot asked early on its pull
 * requests ([EarlyReviewersService]) has reviewed them — once, on any commit: a bot that does not review again after Cruise's
 * fixes would otherwise hold the moment until the wait is over — and Cruise owes no answer to a comment. Or the wait for them,
 * from the start of Review, is over ([DeliverySettingKeys.REVIEW_BOTS_WAIT_MINUTES]), and the log says who did not review.
 *
 * Then the task's Jira issue moves to the status the project named for the moment — only from a status Cruise left it in (none
 * yet, work started, entering Review): one a person chose, or the issue moved on by a person's review, stays.
 */
@Component
class ReviewBotsDone(
    private val settings: DeliverySettingsResolver,
    private val gitHubClient: GitHubClient,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskLog: TaskLog,
) {
    /** The check of the monitor's pass over [task] in Review: [owed] says whether a comment of the pass is still unanswered. */
    fun check(
        task: DeliveryTask,
        org: String,
        targets: List<DeliveryRepoTarget>,
        owed: Boolean,
        now: Instant = Instant.now(),
    ) {
        if (task.phase != DeliveryPhase.REVIEW) return
        val status = settings.jiraStatus(JiraStep.REVIEW_BOTS_DONE) ?: return
        if (!leftByCruise(task.jiraStatus, status)) return
        val notYet = notReviewed(org, targets)
        val unanswered = owed || targets.any { PortalReplies.idsOf(it.reviewOwedCommentIds).isNotEmpty() }
        val wait = settings.getInt(DeliverySettingKeys.REVIEW_BOTS_WAIT_MINUTES, DEFAULT_WAIT_MINUTES).coerceIn(0, MAX_WAIT_MINUTES)
        // With Review's start not recorded there is nothing to count the wait from: it is not waited for, rather than forever.
        val since =
            task.phaseTimings
                .filter { it.phase == DeliveryPhase.REVIEW }
                .mapNotNull { it.startedAt }
                .maxOrNull()
        val waitedOut = since == null || Duration.between(since, now) >= Duration.ofMinutes(wait.toLong())
        if ((notYet.isNotEmpty() || unanswered) && !waitedOut) return
        if (!taskJiraStatusService.moveTo(task, JiraStep.REVIEW_BOTS_DONE)) return
        val why =
            if (notYet.isEmpty() && !unanswered) {
                "the review bots reviewed the pull requests and Cruise answered them"
            } else {
                (
                    if (since ==
                        null
                    ) {
                        "Review's start is not recorded, so the review bots were not waited for"
                    } else {
                        "waited $wait min for the review bots"
                    }
                ) +
                    (if (notYet.isNotEmpty()) "; not reviewed yet: ${notYet.joinToString(", ")}" else "") +
                    (if (unanswered) "; comments still unanswered" else "")
            }
        taskLog.append(task, "\n--- JIRA: $why — moved to '$status' ---\n")
    }

    /** Whether the issue's [current] status is one Cruise left it in, short of [target]: none yet, work started, entering Review. */
    private fun leftByCruise(
        current: String?,
        target: String,
    ): Boolean {
        val now = current?.trim().orEmpty()
        if (now.equals(target, ignoreCase = true)) return false
        val cruise = listOfNotNull(settings.jiraStatus(JiraStep.WORK_START), settings.jiraStatus(JiraStep.IMPLEMENT_DONE))
        return now.isEmpty() || cruise.any { it.equals(now, ignoreCase = true) }
    }

    /** The bots asked early on [targets]' open pull requests that have not reviewed them yet, as `repo: login`. */
    private fun notReviewed(
        org: String,
        targets: List<DeliveryRepoTarget>,
    ): List<String> {
        val bots = settings.botLogins()
        return targets.flatMap { target ->
            val number = PrUrls.numberOf(target.prUrl) ?: return@flatMap emptyList()
            val asked = EarlyReviewersService.logins(target.earlyReviewersRequested).filter { login -> bots.any { ReviewLogins.same(it, login) } }
            if (asked.isEmpty()) return@flatMap emptyList()
            val reviewed = TaskGitHubIdentityService.asPortal { gitHubClient.getPrReviews(org, target.repo, number) }.map { it.user }
            asked.filterNot { bot -> reviewed.any { ReviewLogins.same(it, bot) } }.map { "${target.repo}: $it" }
        }
    }

    companion object {
        const val DEFAULT_WAIT_MINUTES = 120

        /** A day: a longer wait is no wait anybody meant. */
        const val MAX_WAIT_MINUTES = 1440
    }
}
