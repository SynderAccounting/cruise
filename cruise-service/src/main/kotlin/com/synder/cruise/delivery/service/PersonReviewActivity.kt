package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.GitHubClient
import org.springframework.stereotype.Component

/**
 * Whether a person has looked at a pull request — reviewed it, or commented on its code: what moves the task's Jira issue to the
 * project's status for review activity. Not a person: a review bot (Bot PR reviewers, or an account GitHub calls a bot), Cruise's
 * own account, the pull request's author, or a reply Cruise posted under someone's token, which carries its mark.
 */
@Component
class PersonReviewActivity(
    private val gitHubClient: GitHubClient,
    private val settings: DeliverySettingsResolver,
) {
    fun seen(
        org: String,
        repo: String,
        number: Int,
        author: String?,
    ): Boolean {
        val notPeople =
            (settings.botLogins() + listOfNotNull(author, settings.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "").takeIf { it.isNotBlank() }))
                .map { ReviewLogins.key(it) }
                .toSet()
        return gitHubClient.reviewActivity(org, repo, number).any { activity ->
            activity.login.isNotBlank() &&
                !activity.bot &&
                ReviewLogins.key(activity.login) !in notPeople &&
                PortalReplies.MARKER !in activity.body &&
                PortalReplies.NOTICE !in activity.body
        }
    }
}
