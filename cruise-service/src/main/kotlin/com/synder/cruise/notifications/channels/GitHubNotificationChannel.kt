package com.synder.cruise.notifications.channels

import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.notifications.ChannelAvailability
import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.ChannelOutcome
import com.synder.cruise.notifications.EventSubject
import com.synder.cruise.notifications.MentionPeople
import com.synder.cruise.notifications.MentionRole
import com.synder.cruise.notifications.NotificationChannel
import com.synder.cruise.notifications.OutgoingMessage
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * A comment on GitHub issues, under the portal's own GitHub identity and signed `Cruise Developer:`. Where: an event about one
 * issue ([EventSubject.ISSUE]) — that issue, when it is GitHub's; anything else — every GitHub issue linked to the task (the
 * one a GitHub task was made from among them), each told which task and where it is.
 */
@Component
class GitHubNotificationChannel(
    private val gitHub: GitHubClient,
    private val links: TaskLinkRepository,
    private val people: MentionPeople,
    private val credentials: CredentialResolver,
) : NotificationChannel {
    override val id = ChannelIds.GITHUB
    override val title = "GitHub"
    override val description = "A comment on the task's GitHub issues — the one it came from and any linked."
    override val roles = listOf(MentionRole.REVIEWERS)
    override val connectionSection = "c-github"

    override fun availability(): ChannelAvailability =
        if (credentials.resolveOrNull(IntegrationKeys.GITHUB_TOKEN).isNullOrBlank()) {
            ChannelAvailability(false, "GitHub is not connected")
        } else {
            ChannelAvailability(true)
        }

    override fun deliver(message: OutgoingMessage): List<ChannelOutcome> {
        val event = message.event
        val aboutOne = event.type.subject == EventSubject.ISSUE
        val refs =
            if (aboutOne) {
                listOfNotNull(event.subject?.takeIf { it.provider == LinkProvider.GITHUB }?.key)
            } else {
                event.task.id
                    ?.let {
                        links.findByTaskIdOrderByCreatedAtAsc(
                            it,
                        )
                    }.orEmpty()
                    .filter { it.provider == LinkProvider.GITHUB }
                    .map { it.externalId }
            }
        val mentions = people.gitHubLogins(event, message.destination.mention).joinToString("") { "@$it " }
        val body =
            if (aboutOne) {
                "$mentions${DeliveryBotComment.MARKER}: ${message.text}"
            } else {
                "$mentions${DeliveryBotComment.MARKER}: ${event.task.issueKey} — ${message.text}" +
                    message.fields["taskUrl"]
                        ?.takeIf { it.isNotBlank() }
                        ?.let { "\n$it" }
                        .orEmpty()
            }
        return refs.mapNotNull { key ->
            val ref = GitHubIssueRef.parse(key) ?: return@mapNotNull null
            try {
                TaskGitHubIdentityService.asPortal { gitHub.commentOnIssue(ref.org, ref.repo, ref.number, body) }
                ChannelOutcome(id, key, delivered = true)
            } catch (e: Exception) {
                logger.warn { "GitHub comment on $key for ${event.task.issueKey} failed: ${e.message}" }
                ChannelOutcome(id, key, delivered = false, error = e.message ?: e.javaClass.simpleName)
            }
        }
    }
}
