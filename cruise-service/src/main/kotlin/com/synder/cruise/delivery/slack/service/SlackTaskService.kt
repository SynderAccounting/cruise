package com.synder.cruise.delivery.slack.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.JiraCreateFields
import com.synder.cruise.delivery.service.NewTaskTarget
import com.synder.cruise.delivery.service.TaskActionPermission
import com.synder.cruise.delivery.slack.SlackTarget
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.service.ProjectReach
import com.synder.cruise.tenancy.service.ProjectRoles
import java.util.UUID
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

@Service
class SlackTaskService(
    private val userRepository: UserRepository,
    private val jiraClient: JiraClient,
    private val deliveryService: DeliveryService,
    private val slackClient: SlackClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val jiraCreateFields: JiraCreateFields,
    private val portalLinks: PortalLinks,
    private val reach: ProjectReach,
    private val roles: ProjectRoles,
    /** Where a new task goes. Null only in tests that build this by hand: a Jira issue. */
    private val newTaskTarget: NewTaskTarget? = null,
) {
    /**
     * The portal's own spelling of the address Slack reports — in any case, as the portal's addresses are unique ignoring
     * it — when it reaches project [projectId]: an enabled account of a member who reaches that project, by the
     * one-statement check a task's GitHub owner is chosen by ([ProjectReach]). Null otherwise: an unknown or disabled
     * account, someone outside the organization, a member without that project. Whether they may make tasks there is their
     * role's to say ([handleSubmission]).
     */
    fun authorizedAs(
        email: String,
        projectId: UUID,
    ): String? {
        val user = userRepository.findAllByEmailInAnyCase(email.trim()).singleOrNull()?.takeIf { it.enabled } ?: return null
        return user.email.takeIf { reach.reaches(it, projectId) }
    }

    /** Creates a Jira issue from the Slack input, ingests it as a SLACK-sourced task, optionally starts it. */
    fun createAndMaybeStart(
        email: String,
        title: String,
        description: String,
        startImmediately: Boolean,
    ): DeliveryTaskResponse = createAndMaybeStartReporting(email, title, description, startImmediately).task

    /**
     * [createAndMaybeStart], with what became of the start: the task as the start left it when it was accepted, and why
     * not when it was refused. A start is answered at once and prepared afterwards, so accepted is all there is to say.
     */
    private fun createAndMaybeStartReporting(
        email: String,
        title: String,
        description: String,
        startImmediately: Boolean,
    ): SlackCreation {
        val task =
            if (newTaskTarget?.inJira() == false) {
                // Made in Cruise: no Jira issue; it works in the project's primary repository until someone
                // picks others on its card.
                deliveryService.createInCruise(
                    CreateCruiseTaskRequest(
                        title = title,
                        description = description,
                        repos = listOfNotNull(PrimaryRepo.of(deliverySettingsResolver)),
                    ),
                    email,
                    TaskSource.SLACK,
                )
            } else {
                val key =
                    jiraClient.createIssue(
                        deliverySettingsResolver.jiraProjectKey(),
                        title,
                        description,
                        "Task",
                        jiraCreateFields.defaults(),
                    )
                deliveryService.createFromJira(key, email, TaskSource.SLACK)
            }
        if (!startImmediately) return SlackCreation(task, started = false, startRefusal = null)
        return try {
            SlackCreation(deliveryService.startPhase(UUID.fromString(task.id)), started = true, startRefusal = null)
        } catch (e: Exception) {
            logger.warn { "Slack task ${task.issueKey} created but auto-start failed: ${e.message}" }
            SlackCreation(task, started = false, startRefusal = e.message ?: e.javaClass.simpleName)
        }
    }

    private class SlackCreation(
        val task: DeliveryTaskResponse,
        val started: Boolean,
        val startRefusal: String?,
    )

    /**
     * The modal's submission, in [target]'s project: run as it, since `@Async` carries the caller's tenant
     * ([com.synder.cruise.tenancy.TenantTaskDecoratorConfig]). Answered by a DM — refused unless the person reaches the
     * project ([authorizedAs]) and holds a role that acts in it, by the rule the web follows ([TaskActionPermission]).
     */
    @Async
    fun handleSubmission(
        target: SlackTarget,
        slackUserId: String,
        title: String,
        description: String,
        startImmediately: Boolean,
    ) {
        val email = slackClient.lookupEmail(slackUserId)?.let { authorizedAs(it, target.projectId) }
        if (email == null) {
            slackClient.sendDm(
                slackUserId,
                "⛔ You don't have access to ${target.projectName} on Cruise — ask a manager of ${target.organizationName}.",
            )
            return
        }
        TaskActionPermission.refusal(roles.rolesIn(email, target.projectId), null)?.let { refusal ->
            slackClient.sendDm(slackUserId, "⛔ You can't create tasks in ${target.projectName} on Cruise. $refusal.")
            return
        }
        try {
            val creation = createAndMaybeStartReporting(email, title, description, startImmediately)
            val task = creation.task
            val start =
                when {
                    creation.started -> "; the start of ${task.phase} was accepted"
                    creation.startRefusal != null -> ", but its start was refused: ${creation.startRefusal.removeSuffix(".")}"
                    else -> ""
                }
            slackClient.sendDm(slackUserId, "✅ ${task.issueKey} — \"${task.summary}\" created$start.\n${links(task.issueKey, task.tracker)}")
        } catch (e: Exception) {
            slackClient.sendDm(slackUserId, "⚠️ Couldn't create the task: ${e.message}")
        }
    }

    /**
     * Where the task lives: its card on this portal, under its project's address (none when FRONTEND_URL is blank), and
     * its Jira issue — none for a task made in Cruise. The project is the organization's Slack project, which the
     * submission runs as.
     */
    private fun links(
        issueKey: String,
        tracker: TaskTracker,
    ): String {
        val portal = portalLinks.taskUrl(portalLinks.projectAddress(), issueKey)
        if (tracker == TaskTracker.NONE) return portal?.let { "📋 $it" } ?: ""
        val jira = "🔗 ${jiraClient.browseBaseUrl()}/$issueKey"
        return if (portal == null) jira else "📋 $portal · $jira"
    }
}
