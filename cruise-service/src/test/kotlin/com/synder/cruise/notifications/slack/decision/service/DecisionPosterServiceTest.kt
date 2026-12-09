package com.synder.cruise.notifications.slack.decision.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito

/** A decision posted to the task's Jira issue as Cruise's comment, signed; the channel hears of it, or its poster why not. */
class DecisionPosterServiceTest {
    private val orgId = UUID.randomUUID()
    private val projectId = UUID.randomUUID()
    private val task =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }
    private val target =
        object : TaskTarget {
            override val projectId = this@DecisionPosterServiceTest.projectId
            override val taskId = task.id!!
        }
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java).also { Mockito.`when`(it.findById(task.id!!)).thenReturn(Optional.of(task)) }
    private val tenancy =
        Mockito.mock(Tenancy::class.java).also {
            Mockito.`when`(it.tenantOf(projectId)).thenReturn(Tenant(orgId, projectId, "acme-web"))
        }
    private val taskLog = taskLogSpy(tasks)

    private val comments = mutableListOf<String>()
    private var jiraDown = false
    private val jira: JiraClient =
        Mockito.mock(JiraClient::class.java) { call ->
            if (call.method.name == "addMultilineCommentWithMentions") {
                if (jiraDown) throw IllegalStateException("Jira answered 503")
                comments += call.arguments[1] as String
            }
            null
        }
    private val said = mutableListOf<String>()
    private val whispered = mutableListOf<String>()
    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "sendMessage" -> "1.1".also { said += call.arguments[1] as String }
                "sendEphemeral" -> whispered += call.arguments[2] as String
            }
            if (call.method.name == "sendMessage") "1.1" else null
        }
    private val poster = DecisionPosterService(tenancy, tasks, jira, slack, taskLog)

    @Test
    fun `the decision is Cruise's comment on the issue signed by who posted it, and the channel hears of it`() {
        poster.post(target, "C-TASK", "U-KATE", "kate@acme.example", "Use the company currency.\nRound half up.")

        assertThat(comments.single())
            .isEqualTo(
                "${DeliveryBotComment.MARKER}: Decision agreed in Slack, posted by kate@acme.example:\nUse the company currency.\nRound half up.",
            )
        assertThat(
            said.single(),
        ).isEqualTo("Decision on ACME-142 posted to Jira by kate@acme.example:\n> Use the company currency.\n> Round half up.")
        assertThat(taskLog.textAppendedTo(task)).contains("DECISION posted to Jira from Slack by kate@acme.example")
        Mockito.verify(slack, Mockito.never()).sendEphemeral(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
    }

    @Test
    fun `a decision Jira would not take is told to who posted it, and the log keeps why`() {
        jiraDown = true

        poster.post(target, "C-TASK", "U-KATE", "kate@acme.example", "Use the company currency.")

        assertThat(said).isEmpty()
        assertThat(whispered.single()).isEqualTo("The decision could not be posted to ACME-142 in Jira: Jira answered 503")
        assertThat(taskLog.textAppendedTo(task)).contains("could not be posted to Jira: Jira answered 503")
    }
}
