package com.synder.cruise.notifications.slack

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.NotificationsConfig
import com.synder.cruise.notifications.SlackChannelSettings
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.notifications.slack.repository.SlackQuestionTarget
import com.synder.cruise.notifications.slack.repository.TaskKeyRepository
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.notifications.slack.service.SlackMessage
import com.synder.cruise.notifications.slack.service.SlackStatusRequestsService
import com.synder.cruise.notifications.slack.service.TaskChannelStatusService
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** Asking Cruise in Slack where a task stands: in its channel anyone may, elsewhere only a member of its project gets it. */
class SlackStatusRequestsServiceTest {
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
            override val projectId = this@SlackStatusRequestsServiceTest.projectId
            override val taskId = task.id!!
        }

    private val channels =
        Mockito.mock(TaskSlackChannelRepository::class.java).also { Mockito.`when`(it.findTarget(orgId, "C-TASK")).thenReturn(target) }
    private val keys = Mockito.mock(TaskKeyRepository::class.java).also { Mockito.`when`(it.findByKey(orgId, "ACME-142")).thenReturn(listOf(target)) }
    private val questions =
        Mockito.mock(SlackQuestionRepository::class.java).also {
            Mockito.`when`(it.findTarget(orgId, "C-TASK", "9.0")).thenReturn(
                object : SlackQuestionTarget {
                    override val projectId = this@SlackStatusRequestsServiceTest.projectId
                    override val questionId: UUID = UUID.randomUUID()
                },
            )
        }
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java).also { Mockito.`when`(it.findById(task.id!!)).thenReturn(Optional.of(task)) }
    private val tenancy =
        Mockito.mock(Tenancy::class.java).also {
            Mockito.`when`(it.tenantOf(projectId)).thenReturn(Tenant(orgId, projectId, "acme-web"))
        }

    /** Everything Cruise said, as channel → thread → text. */
    private val said = mutableListOf<Triple<String, String?, String>>()
    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "lookupEmail" -> mapOf("U-KATE" to "kate@acme.example", "U-GUEST" to "guest@else.example")[call.arguments[0]]
                "sendMessage" -> {
                    said += Triple(call.arguments[0] as String, call.arguments[2] as String?, call.arguments[1] as String)
                    "1.1"
                }
                else -> null
            }
        }

    /** Every status given, as channel → thread. */
    private val statuses = mutableListOf<Pair<String, String?>>()
    private val taskChannelStatusService: TaskChannelStatusService =
        Mockito.mock(TaskChannelStatusService::class.java) { call ->
            if (call.method.name == "reply") statuses += (call.arguments[1] as String) to (call.arguments[2] as String?)
            null
        }
    private val settings =
        Mockito.mock(NotificationSettings::class.java).also {
            Mockito
                .`when`(
                    it.config(),
                ).thenReturn(NotificationsConfig(slackChannel = SlackChannelSettings(enabled = true, statusWords = listOf("status", "info"))))
        }
    private val requests =
        SlackStatusRequestsService(
            channels,
            keys,
            questions,
            tasks,
            tenancy,
            slack,
            taskChannelStatusService,
            settings,
            portalUsers("kate@acme.example"),
        )

    private fun message(
        text: String,
        channel: String = "C-TASK",
        thread: String? = null,
        user: String = "U-GUEST",
        type: String = "message",
        channelType: String? = "channel",
    ) = SlackMessage(type, channel, channelType, "5.0", thread, user, text)

    @Test
    fun `a status word in the task's channel gets anyone the status in its thread, and other words are left alone`() {
        assertThat(requests.word(orgId, message("Status?"))).isTrue()
        assertThat(requests.word(orgId, message("what is the status"))).isFalse()
        assertThat(requests.word(orgId, message("status", channel = "C-OTHER"))).isFalse()

        assertThat(statuses).containsExactly("C-TASK" to "5.0")
    }

    @Test
    fun `a status word is told from other words in the task's channel, without answering it`() {
        assertThat(requests.isWord(orgId, message("<@UBOT> Info!", thread = "9.0"))).isTrue()
        assertThat(requests.isWord(orgId, message("<@UBOT> use the account currency", thread = "9.0"))).isFalse()
        assertThat(requests.isWord(orgId, message("status", channel = "C-OTHER"))).isFalse()

        assertThat(statuses).isEmpty()
    }

    @Test
    fun `in a question's thread a status word asks for the taskChannelStatusService, and is no answer`() {
        assertThat(requests.word(orgId, message("info", thread = "9.0"))).isTrue()

        assertThat(statuses).containsExactly("C-TASK" to "9.0")
    }

    @Test
    fun `a mention in the task's channel gets the taskChannelStatusService, unless it answers the question whose thread it is in`() {
        requests.mention(orgId, message("<@UBOT> where are we?", type = SlackMessage.APP_MENTION, channelType = null))
        requests.mention(orgId, message("<@UBOT> use the company currency", thread = "9.0", type = SlackMessage.APP_MENTION, channelType = null))
        requests.mention(orgId, message("<@UBOT> status", thread = "9.0", type = SlackMessage.APP_MENTION, channelType = null))

        assertThat(statuses).containsExactly("C-TASK" to "5.0", "C-TASK" to "9.0")
    }

    @Test
    fun `elsewhere a member asking by the task's key gets its taskChannelStatusService, and anybody else hears of no task they can see`() {
        requests.mention(
            orgId,
            message("<@UBOT> acme-142?", channel = "C-TEAM", user = "U-KATE", type = SlackMessage.APP_MENTION, channelType = null),
        )
        requests.mention(
            orgId,
            message("<@UBOT> ACME-142", channel = "C-TEAM", user = "U-GUEST", type = SlackMessage.APP_MENTION, channelType = null),
        )
        requests.mention(orgId, message("<@UBOT> ACME-999", channel = "C-TEAM", user = "U-KATE", type = SlackMessage.APP_MENTION, channelType = null))

        assertThat(statuses).containsExactly("C-TEAM" to "5.0")
        val refusals = said.map { it.third }
        assertThat(refusals).containsExactly(
            "No task ACME-142 that you can see in Cruise: there is none, or you are not a member of its project.",
            "No task ACME-999 that you can see in Cruise: there is none, or you are not a member of its project.",
        )
    }

    @Test
    fun `a direct message is answered there, not in a thread, and one with no key says how to ask`() {
        requests.direct(orgId, message("ACME-142", channel = "D-KATE", user = "U-KATE", channelType = "im"))
        requests.direct(orgId, message("status", channel = "D-KATE", user = "U-KATE", channelType = "im"))

        assertThat(statuses).containsExactly("D-KATE" to null)
        assertThat(said.single()).isEqualTo(Triple("D-KATE", null, SlackStatusRequestsService.HELP))
    }
}
