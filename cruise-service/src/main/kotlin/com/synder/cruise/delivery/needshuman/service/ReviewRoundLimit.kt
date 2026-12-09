package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.service.PortalReplies
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The review rounds a pull request may have ([ReviewRounds]): the project's [DeliverySettingKeys.REVIEW_ROUNDS_MAX], and as many
 * again each time a person let Cruise go on past them. At the limit the task stops for a person, once, and the pull request
 * hears why from Cruise itself.
 */
@Component
class ReviewRoundLimit(
    private val settings: DeliverySettingsResolver,
    private val needsHumanFlagsService: NeedsHumanFlagsService,
    private val gitHubClient: GitHubClient,
) {
    fun max(): Int = settings.getInt(DeliverySettingKeys.REVIEW_ROUNDS_MAX, DEFAULT_MAX).coerceAtLeast(1)

    /** The rounds [repo]'s pull request [prNumber] may have now. */
    fun allowed(
        taskId: UUID,
        repo: String,
        prNumber: Int,
    ): Int = max() * (1 + needsHumanFlagsService.roundLimitsPassed(taskId, repo, prNumber))

    /**
     * Whether [repo]'s pull request [prNumber] on [org] had every round it may, [rounds] of its [allowed]: then no new round
     * starts, the task stops for a person — raised once — and the pull request is told so in a comment of Cruise's own.
     */
    fun reached(
        task: DeliveryTask,
        org: String,
        repo: String,
        prNumber: Int,
        rounds: Int,
        allowed: Int,
    ): Boolean {
        if (task.id == null || rounds < allowed) return false
        val detail = "$repo #$prNumber has had $rounds of its $allowed review rounds; its new comments wait for a person."
        if (needsHumanFlagsService.raise(task, NeedsHumanReason.REVIEW_ROUND_LIMIT, detail, RAISED_BY, repo, prNumber)) {
            runCatching { TaskGitHubIdentityService.asPortal { gitHubClient.commentOnPullRequest(org, repo, prNumber, notice(rounds, allowed)) } }
                .onFailure { logger.warn { "${task.issueKey}: could not tell $repo #$prNumber of its round limit: ${it.message}" } }
        }
        return true
    }

    companion object {
        const val DEFAULT_MAX = 10
        const val RAISED_BY = "the review round limit"

        /** What every reply of round [round] of [allowed] ends with, before the marker. */
        fun line(
            round: Int,
            allowed: Int,
        ): String = "Review round $round of $allowed"

        fun notice(
            rounds: Int,
            allowed: Int,
        ): String =
            "Review round limit reached ($rounds of $allowed): Cruise stops answering on this pull request until a person " +
                "decides how it goes on.\n\n${PortalReplies.NOTICE}"
    }
}
