package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Who a mention role is, in the form each channel needs: an email (Slack finds the person by it), a Jira account id, a GitHub
 * login. People are matched across the trackers by email; a role Cruise cannot turn into the form asked for is nobody there.
 * The reporter's email and those of the people in the QA field are the ones the task's Jira issue shows, read when a message
 * names them: Jira shows an email unless the instance or the person hides it.
 */
@Component
class MentionPeople(
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    /** Reads the reporter and the QA field off the task's issue; none where nothing names them, as in tests built by hand. */
    private val jira: JiraClient? = null,
) {
    /** The emails [roles] are for [event]'s task, in order, each once. */
    fun emails(
        event: NotificationEvent,
        roles: Collection<MentionRole>,
    ): List<String> {
        // The issue is a Jira call: read only when a role asks for the reporter, the QA field or the product owners, and once.
        val issue by lazy { issueOf(event.task) }
        return roles
            .flatMap { role ->
                when (role) {
                    MentionRole.ASKED -> listOfNotNull(event.asked?.email)
                    MentionRole.OWNER -> listOfNotNull(taskGitHubIdentityService.ownerOf(event.task))
                    MentionRole.ASSIGNEE -> listOfNotNull(event.task.assigneeEmail)
                    MentionRole.REPORTER -> listOfNotNull(issue?.reporterEmail)
                    MentionRole.QA -> issue?.qaEmails.orEmpty()
                    MentionRole.PRODUCT_OWNER -> issue?.productOwnerEmails.orEmpty()
                    MentionRole.APPROVER -> listOfNotNull(event.approver)
                    MentionRole.REVIEWERS -> emptyList()
                }
            }.mapNotNull { it.trim().takeIf { email -> email.contains('@') } }
            .distinctBy { it.lowercase() }
    }

    /** [task]'s Jira issue, for the people it names; null with no issue, or when Jira cannot be read. */
    private fun issueOf(task: DeliveryTask): JiraIssue? {
        val client = jira?.takeIf { task.inJira } ?: return null
        return runCatching { client.getIssue(task.issueKey) }
            .onFailure { logger.warn { "The people of ${task.issueKey} could not be read from Jira: ${it.message}" } }
            .getOrNull()
    }

    /** The Jira account ids [roles] are on [issue] (read by the caller; null when it could not be). */
    fun jiraAccountIds(
        event: NotificationEvent,
        roles: Collection<MentionRole>,
        issue: JiraIssue?,
    ): List<String> =
        roles
            .flatMap { role ->
                when (role) {
                    MentionRole.ASKED -> listOfNotNull(event.asked?.jiraAccountId)
                    MentionRole.ASSIGNEE -> listOfNotNull(issue?.assigneeAccountId)
                    MentionRole.REPORTER -> listOfNotNull(issue?.reporterAccountId)
                    MentionRole.QA -> issue?.qaAccountIds.orEmpty()
                    MentionRole.PRODUCT_OWNER -> issue?.productOwnerAccountIds.orEmpty()
                    else -> emptyList()
                }
            }.filter { it.isNotBlank() }
            .distinct()

    /** The GitHub logins [roles] are: the reviewers asked on the task's pull requests. */
    fun gitHubLogins(
        event: NotificationEvent,
        roles: Collection<MentionRole>,
    ): List<String> {
        if (MentionRole.REVIEWERS !in roles) return emptyList()
        return event.task.repoTargets
            .flatMap { it.reviewersRequested?.split(',').orEmpty() }
            .map { it.trim().removePrefix("@") }
            .filter { LOGIN.matches(it) }
            .distinctBy { it.lowercase() }
    }

    private companion object {
        val LOGIN = Regex("""[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})""")
    }
}
