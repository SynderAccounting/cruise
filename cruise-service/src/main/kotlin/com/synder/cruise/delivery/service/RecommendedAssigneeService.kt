package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.RecommendedReviewers
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.security.repository.UserRepository
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * After Implement's result, a task's Jira issue with no assignee gets the reviewer the implement agent recommended first, while
 * the project says so ([DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER]): their GitHub login, the member of the project who
 * has that account ([GitHubPeople]), that member's Jira account by email, the assignee — and the issue says why
 * ([EventType.ASSIGNEE_SET]). Nobody is guessed: a link the chain does not find is a line in the task's log, and the issue keeps
 * no assignee. Only the issue's assignee changes: the task's owner in Cruise stays who it is. Never throws.
 */
@Service
class RecommendedAssigneeService(
    private val settings: DeliverySettingsResolver,
    private val jira: JiraClient,
    private val people: GitHubPeople,
    private val users: UserRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val notifierService: NotifierService,
) {
    fun afterImplement(task: DeliveryTask) {
        if (!task.inJira || !settings.getBoolean(DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER, false)) return
        try {
            val (repo, login) =
                task.repoTargets.firstNotNullOfOrNull { target ->
                    RecommendedReviewers.parse(target.recommendedReviewers).firstOrNull()?.let { target.repo to it }
                } ?: return
            val issue = jira.getIssue(task.issueKey)
            if (!issue.assigneeAccountId.isNullOrBlank() || !issue.assignee.isNullOrBlank()) return
            val email =
                people.emailOf(login, task)
                    ?: return note(task, "no member of the project has $login, the reviewer recommended for $repo, as their GitHub account")
            val account = jira.accountIdByEmail(email) ?: return note(task, "Jira has no account for $email, the reviewer recommended for $repo")
            jira.assign(task.issueKey, account)
            val name = users.findByEmail(email)?.let { listOfNotNull(it.firstName, it.lastName).joinToString(" ").trim() }?.ifEmpty { null } ?: email
            taskWriter.update(task.id!!) { fresh ->
                fresh.assignee = name
                fresh.assigneeEmail = email
            }
            taskLog.append(task, "\n--- JIRA: assigned to $email, the reviewer the implement agent recommended for $repo ($login) ---\n")
            notifierService.notify(NotificationEvent(EventType.ASSIGNEE_SET, task, mapOf("assignee" to name, "repo" to repo)))
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}: the recommended reviewer could not be made the assignee: ${e.message}" }
            note(task, "could not make the recommended reviewer the assignee: ${e.message}")
        }
    }

    private fun note(
        task: DeliveryTask,
        why: String,
    ) = taskLog.append(task, "\n--- JIRA: the issue keeps no assignee — $why ---\n")
}
