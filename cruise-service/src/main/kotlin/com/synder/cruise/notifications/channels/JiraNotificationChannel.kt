package com.synder.cruise.notifications.channels

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.jiraErrorText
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
 * A comment on Jira, signed `Cruise Developer:` (how Cruise knows its own comments), the mentions first. Where:
 * - an event about one issue ([EventSubject.ISSUE]) — that issue, when it is Jira's;
 * - a question — the one issue answers are read from: the task's own, else the first Jira issue linked to it;
 * - anything else — the task's own issue and every Jira issue linked to it; a linked one is told which task and where it is.
 */
@Component
class JiraNotificationChannel(
    private val jira: JiraClient,
    private val links: TaskLinkRepository,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val people: MentionPeople,
    private val credentials: CredentialResolver,
) : NotificationChannel {
    override val id = ChannelIds.JIRA
    override val title = "Jira"
    override val description = "A comment on the task's Jira issue — its own, or the one linked to it."
    override val roles = listOf(MentionRole.ASKED, MentionRole.ASSIGNEE, MentionRole.REPORTER, MentionRole.PRODUCT_OWNER, MentionRole.QA)
    override val connectionSection = "c-jira"

    override fun availability(): ChannelAvailability {
        val oauth = !credentials.resolveOrNull(IntegrationKeys.JIRA_OAUTH).isNullOrBlank()
        val token =
            !credentials.resolveOrNull(IntegrationKeys.JIRA_URL).isNullOrBlank() &&
                !credentials.resolveOrNull(IntegrationKeys.JIRA_TOKEN).isNullOrBlank()
        return if (oauth || token) ChannelAvailability(true) else ChannelAvailability(false, "Jira is not connected")
    }

    override fun deliver(message: OutgoingMessage): List<ChannelOutcome> =
        targets(message).map { (key, own) ->
            val body =
                if (own) {
                    "${DeliveryBotComment.MARKER}: ${message.text}"
                } else {
                    "${DeliveryBotComment.MARKER}: ${message.event.task.issueKey} — ${message.text}" +
                        message.fields["taskUrl"]
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "\n$it" }
                            .orEmpty()
                }
            try {
                val roles = message.destination.mention
                val issue = if (roles.any { it in ISSUE_ROLES }) read(key) else null
                val ids = people.jiraAccountIds(message.event, roles, issue)
                val posted = jira.addMultilineCommentWithMentions(key, body, ids)
                ChannelOutcome(
                    channel = id,
                    target = key,
                    delivered = true,
                    jiraComment = posted,
                    unmentioned = if (roles.isNotEmpty() && ids.isEmpty()) roles.map { it.label } else emptyList(),
                )
            } catch (e: Exception) {
                logger.warn { "Jira comment on $key for ${message.event.task.issueKey} failed: ${e.message}" }
                ChannelOutcome(id, key, delivered = false, error = jiraErrorText(e.message ?: e.javaClass.simpleName))
            }
        }

    /** Each issue the message goes to, and whether it is the task's own (written plain) or linked to it (told which task). */
    private fun targets(message: OutgoingMessage): List<Pair<String, Boolean>> {
        val event = message.event
        val task = event.task
        if (event.type.subject == EventSubject.ISSUE) {
            return listOfNotNull(event.subject?.takeIf { it.provider == LinkProvider.JIRA }?.let { it.key to true })
        }
        if (event.type.question != null) {
            return listOfNotNull(taskJiraStatusService.jiraKeyOf(task)?.let { it to (task.inJira && it == task.issueKey) })
        }
        val own = if (task.inJira) listOf(task.issueKey to true) else emptyList()
        return own + linked(task).filter { key -> own.none { it.first == key } }.map { it to false }
    }

    private fun linked(task: DeliveryTask): List<String> =
        task.id
            ?.let { links.findByTaskIdOrderByCreatedAtAsc(it) }
            .orEmpty()
            .filter { it.provider == LinkProvider.JIRA }
            .map { it.externalId }

    private fun read(key: String): JiraIssue? =
        runCatching { jira.getIssue(key) }
            .onFailure { logger.warn { "Jira issue $key could not be read for its mentions: ${it.message}" } }
            .getOrNull()

    private companion object {
        /** The roles whose people are read off the issue commented on. */
        val ISSUE_ROLES = setOf(MentionRole.ASSIGNEE, MentionRole.REPORTER, MentionRole.PRODUCT_OWNER, MentionRole.QA)
    }
}
