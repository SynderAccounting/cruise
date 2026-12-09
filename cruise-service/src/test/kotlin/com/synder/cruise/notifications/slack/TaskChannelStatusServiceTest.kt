package com.synder.cruise.notifications.slack

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.delivery.status.TaskState
import com.synder.cruise.delivery.status.TaskStatus
import com.synder.cruise.delivery.status.TaskStatusReader
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackRefusal
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.NotificationsConfig
import com.synder.cruise.notifications.service.NotificationResult
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.service.TaskChannelStatusService
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** The task's status pinned in its channel: posted first and pinned, edited when it changes, posted again when it is gone. */
class TaskChannelStatusServiceTest {
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java)
    private val taskLog = taskLogSpy(tasks)

    private val posted = mutableListOf<String>()
    private val edited = mutableListOf<String>()
    private val pinned = mutableListOf<String>()
    private var gone = false
    private var archivedInSlack = false
    private var pinRefused = false
    private var connected = true

    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "isConfigured" -> connected
                "sendMessage" -> "1700000000.000${posted.size + 1}".also { posted += it }
                "updateMessage" -> {
                    if (archivedInSlack) throw SlackRefusal("chat.update", "is_archived")
                    if (gone) throw SlackRefusal("chat.update", "message_not_found")
                    edited += call.arguments[1] as String
                    null
                }
                "pin" -> {
                    if (pinRefused) throw SlackRefusal("pins.add", "missing_scope", "pins:write")
                    pinned += call.arguments[1] as String
                    null
                }
                "permalink" -> "https://acme.slack.com/archives/C1/p1700000000000001"
                else -> null
            }
        }

    private val rows = mutableListOf<TaskSlackChannel>()
    private val channels: TaskSlackChannelRepository =
        Mockito.mock(TaskSlackChannelRepository::class.java) { call ->
            when (call.method.name) {
                "save" -> call.arguments[0]
                "findByArchivedAtIsNull" -> rows.toList()
                else -> null
            }
        }

    private var state = TaskState.WAITING
    private val reader: TaskStatusReader =
        Mockito.mock(TaskStatusReader::class.java) { call ->
            if (call.method.name == "of") {
                val task = call.arguments[0] as DeliveryTask
                TaskStatus(
                    task.id,
                    task.issueKey,
                    "Refund memo",
                    DeliveryPhase.REVIEW,
                    state,
                    null,
                    emptyList(),
                    emptyList(),
                    null,
                    null,
                    null,
                    null,
                    null,
                )
            } else {
                null
            }
        }
    private val settings = Mockito.mock(NotificationSettings::class.java).also { Mockito.`when`(it.config()).thenReturn(NotificationsConfig.DEFAULT) }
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
    private val status = TaskChannelStatusService(channels, tasks, reader, slack, settings, ObjectMapper(), taskLog, notifierService)

    private fun task(): DeliveryTask =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }

    private fun channel(task: DeliveryTask) = TaskSlackChannel(task.id!!, "C1", "acme-142")

    @Test
    fun `a channel opened gets the task's status first, pinned, and the issue is told where the channel is`() {
        val task = task()
        val channel = channel(task)

        status.opened(task, channel)

        assertThat(posted).containsExactly("1700000000.0001")
        assertThat(pinned).containsExactly("1700000000.0001")
        assertThat(channel.statusTs).isEqualTo("1700000000.0001")
        assertThat(channel.statusDigest).hasSize(64)
        val event = events.single()
        assertThat(event.type).isEqualTo(EventType.TASK_CHANNEL_OPENED)
        assertThat(event.fields)
            .containsEntry("channel", "#acme-142")
            .containsEntry("channelUrl", "https://acme.slack.com/archives/C1/p1700000000000001")
    }

    @Test
    fun `a status that did not change is not sent again, and one that changed is edited in place`() {
        val task = task()
        val channel = channel(task)
        status.refresh(task, channel)

        status.refresh(task, channel)
        assertThat(posted).hasSize(1)
        assertThat(edited).isEmpty()

        state = TaskState.WORKING
        status.refresh(task, channel)
        assertThat(posted).hasSize(1)
        assertThat(edited).containsExactly("1700000000.0001")
    }

    @Test
    fun `a status that is gone is posted and pinned again`() {
        val task = task()
        val channel = channel(task).also { it.statusTs = "1600000000.0001" }
        gone = true

        status.refresh(task, channel)

        assertThat(posted).containsExactly("1700000000.0001")
        assertThat(pinned).containsExactly("1700000000.0001")
        assertThat(channel.statusTs).isEqualTo("1700000000.0001")
    }

    @Test
    fun `a channel a person archived in Slack is left alone from then on`() {
        val task = task()
        val channel = channel(task).also { it.statusTs = "1600000000.0001" }
        archivedInSlack = true

        status.refresh(task, channel)

        assertThat(channel.archivedAt).isNotNull()
        assertThat(posted).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).contains("#acme-142 is archived or gone (is_archived)")
    }

    @Test
    fun `a status Slack will not pin still stands, and the task's log says why`() {
        val task = task()
        val channel = channel(task)
        pinRefused = true

        status.refresh(task, channel)

        assertThat(channel.statusTs).isEqualTo("1700000000.0001")
        assertThat(taskLog.textAppendedTo(task)).contains("could not be pinned").contains("pins:write")
    }

    @Test
    fun `every open channel of the project is brought up to date, and none while Slack is not connected`() {
        val task = task()
        rows += channel(task)
        Mockito.`when`(tasks.findAllById(setOf(task.id!!))).thenReturn(listOf(task))

        connected = false
        status.refreshOpenChannels()
        assertThat(posted).isEmpty()

        connected = true
        status.refreshOpenChannels()
        assertThat(posted).hasSize(1)
    }
}
