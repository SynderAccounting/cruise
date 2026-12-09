package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotificationResult
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito

/** The reviewer the implement agent recommended becomes the assignee of an issue with none — found, never guessed. */
class RecommendedAssigneeServiceTest {
    private val settings =
        Mockito.mock(DeliverySettingsResolver::class.java).also {
            Mockito.`when`(it.getBoolean(DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER, false)).thenReturn(true)
        }
    private var assignee: String? = null
    private val assigned = mutableListOf<Pair<String, String>>()
    private val jira: JiraClient =
        Mockito.mock(JiraClient::class.java) { call ->
            when (call.method.name) {
                "getIssue" -> issue(assignee)
                "accountIdByEmail" -> mapOf("kate@acme.example" to "acc-kate")[call.arguments[0]]
                "assign" -> {
                    assigned += (call.arguments[0] as String) to (call.arguments[1] as String)
                    null
                }
                else -> null
            }
        }
    private val people =
        Mockito.mock(GitHubPeople::class.java).also {
            Mockito
                .`when`(
                    it.emailOf(
                        ArgumentMatchers.eq("kate-gh") ?: "",
                        ArgumentMatchers.any(DeliveryTask::class.java) ?: DeliveryTask(issueKey = "X"),
                    ),
                ).thenReturn("kate@acme.example")
        }
    private val users =
        Mockito.mock(UserRepository::class.java).also {
            Mockito.`when`(it.findByEmail("kate@acme.example")).thenReturn(User(email = "kate@acme.example", firstName = "Kate", lastName = "Lee"))
        }
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java)
    private val taskLog = taskLogSpy(tasks)
    private val events = mutableListOf<NotificationEvent>()
    private val notifierService: NotifierService =
        Mockito.mock(NotifierService::class.java) { call ->
            if (call.method.name == "notify" && call.arguments.size == 1) {
                events += call.arguments[0] as NotificationEvent
                NotificationResult()
            } else {
                null
            }
        }

    private fun task(
        recommended: String? = "kate-gh, max-gh",
        tracker: TaskTracker = TaskTracker.JIRA,
    ): DeliveryTask =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo", tracker = tracker).also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            it.repoTargets +=
                DeliveryRepoTarget(taskId = it.id!!, repo = "core", branch = "feature/ACME-142").apply { recommendedReviewers = recommended }
            Mockito.`when`(tasks.findById(it.id!!)).thenReturn(Optional.of(it))
        }

    private val writer = taskWriter(tasks)
    private val assigning = RecommendedAssigneeService(settings, jira, people, users, writer, taskLog, notifierService)

    private fun issue(assignee: String?) =
        JiraIssue(
            key = "ACME-142",
            summary = "Refund memo",
            status = "In Progress",
            issueType = "Story",
            assignee = assignee,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = emptyList(),
            customFields = emptyMap(),
        )

    @Test
    fun `an issue with no assignee gets the first reviewer recommended, and says why`() {
        val task = task()

        assigning.afterImplement(task)

        assertThat(assigned).containsExactly("ACME-142" to "acc-kate")
        assertThat(task.assignee).isEqualTo("Kate Lee")
        assertThat(task.assigneeEmail).isEqualTo("kate@acme.example")
        assertThat(events.single().type).isEqualTo(EventType.ASSIGNEE_SET)
        assertThat(events.single().fields).containsEntry("assignee", "Kate Lee").containsEntry("repo", "core")
        assertThat(
            taskLog.textAppendedTo(task),
        ).contains("assigned to kate@acme.example, the reviewer the implement agent recommended for core (kate-gh)")
    }

    @Test
    fun `an issue with an assignee, a task with no recommendation or no Jira issue, and a project that says no stay as they are`() {
        assignee = "Ann"
        assigning.afterImplement(task())
        assignee = null
        assigning.afterImplement(task(recommended = null))
        assigning.afterImplement(task(tracker = TaskTracker.NONE))
        Mockito.`when`(settings.getBoolean(DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER, false)).thenReturn(false)
        assigning.afterImplement(task())

        assertThat(assigned).isEmpty()
        assertThat(events).isEmpty()
    }

    @Test
    fun `a reviewer the chain does not find is a line in the log, and nobody is guessed`() {
        val unknown = task(recommended = "ann-gh")

        assigning.afterImplement(unknown)

        assertThat(assigned).isEmpty()
        assertThat(taskLog.textAppendedTo(unknown)).contains("the issue keeps no assignee — no member of the project has ann-gh")
    }
}
