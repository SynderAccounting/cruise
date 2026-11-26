package com.synder.cruise.notifications

import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.jira.JiraIssue
import org.springframework.stereotype.Component

/**
 * Who a mention role is, in the form each channel needs: an email (Slack finds the person by it), a Jira account id, a GitHub
 * login. People are matched across the trackers by email; a role Cruise cannot turn into the form asked for is nobody there.
 */
@Component
class MentionPeople(
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
) {
    /** The emails [roles] are for [event]'s task, in order, each once. */
    fun emails(
        event: NotificationEvent,
        roles: Collection<MentionRole>,
    ): List<String> =
        roles
            .flatMap { role ->
                when (role) {
                    MentionRole.ASKED -> listOfNotNull(event.asked?.email)
                    MentionRole.OWNER -> listOfNotNull(taskGitHubIdentityService.ownerOf(event.task))
                    MentionRole.ASSIGNEE -> listOfNotNull(event.task.assigneeEmail)
                    MentionRole.APPROVER -> listOfNotNull(event.approver)
                    MentionRole.REPORTER, MentionRole.REVIEWERS -> emptyList()
                }
            }.mapNotNull { it.trim().takeIf { email -> email.contains('@') } }
            .distinctBy { it.lowercase() }

    /** The Jira account ids [roles] are on [issue] (read by the caller; null when it could not be). */
    fun jiraAccountIds(
        event: NotificationEvent,
        roles: Collection<MentionRole>,
        issue: JiraIssue?,
    ): List<String> =
        roles
            .mapNotNull { role ->
                when (role) {
                    MentionRole.ASKED -> event.asked?.jiraAccountId
                    MentionRole.ASSIGNEE -> issue?.assigneeAccountId
                    MentionRole.REPORTER -> issue?.reporterAccountId
                    else -> null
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
