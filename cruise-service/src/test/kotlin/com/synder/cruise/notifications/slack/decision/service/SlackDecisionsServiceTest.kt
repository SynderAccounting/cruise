package com.synder.cruise.notifications.slack.decision.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.slack.decision.DecisionModal
import com.synder.cruise.notifications.slack.repository.TaskKeyRepository
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** "Post decision to Jira": the form for a member of the task's project, a word why not for anybody else, the decision sent on. */
class SlackDecisionsServiceTest {
    private val mapper = ObjectMapper()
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
            override val projectId = this@SlackDecisionsServiceTest.projectId
            override val taskId = task.id!!
        }
    private val targets = Mockito.mock(TaskKeyRepository::class.java).also { Mockito.`when`(it.findTargetById(orgId, task.id!!)).thenReturn(target) }
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java).also { Mockito.`when`(it.findById(task.id!!)).thenReturn(Optional.of(task)) }
    private val tenancy =
        Mockito.mock(Tenancy::class.java).also {
            Mockito.`when`(it.tenantOf(projectId)).thenReturn(Tenant(orgId, projectId, "acme-web"))
        }

    private val modals = mutableListOf<Map<*, *>>()
    private val whispered = mutableListOf<String>()
    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "lookupEmail" -> mapOf("U-KATE" to "kate@acme.example", "U-GUEST" to "guest@else.example")[call.arguments[0]]
                "openModal" -> {
                    modals += call.arguments[1] as Map<*, *>
                    null
                }
                "sendEphemeral" -> {
                    whispered += call.arguments[2] as String
                    null
                }
                else -> null
            }
        }

    /** Every decision sent on, as who → what. */
    private val posted = mutableListOf<Pair<String, String>>()
    private val decisionPosterService: DecisionPosterService =
        Mockito.mock(DecisionPosterService::class.java) { call ->
            if (call.method.name == "post") posted += (call.arguments[3] as String) to (call.arguments[4] as String)
            null
        }
    private val decisions = SlackDecisionsService(targets, tasks, tenancy, portalUsers("kate@acme.example"), slack, decisionPosterService)

    private fun button(user: String) =
        mapper.readTree(
            """{"type":"block_actions","user":{"id":"$user"},"trigger_id":"t1","channel":{"id":"C-TASK"},
               "actions":[{"action_id":"post-decision","value":"${task.id}"}]}""",
        )

    private fun form(
        user: String,
        decision: String,
    ) = mapper.readTree(
        """{"type":"view_submission","user":{"id":"$user"},"view":{"callback_id":"${DecisionModal.CALLBACK_ID}",
           "private_metadata":"${task.id}|C-TASK",
           "state":{"values":{"${DecisionModal.BLOCK}":{"${DecisionModal.ACTION}":{"value":${mapper.writeValueAsString(decision)}}}}}}}""",
    )

    @Test
    fun `a member pressing the button gets the form, carrying the task and the channel`() {
        assertThat(decisions.isButton(button("U-KATE"))).isTrue()

        decisions.open(orgId, button("U-KATE"))

        assertThat(modals.single()["private_metadata"]).isEqualTo("${task.id}|C-TASK")
        assertThat(DecisionModal.taskAndChannel("${task.id}|C-TASK")).isEqualTo(task.id to "C-TASK")
        assertThat(whispered).isEmpty()
    }

    @Test
    fun `anybody else is told why not, in a message only they see`() {
        decisions.open(orgId, button("U-GUEST"))

        assertThat(modals).isEmpty()
        assertThat(whispered).containsExactly(SlackDecisionsService.NOT_A_MEMBER)
    }

    @Test
    fun `a decision sent goes on to Jira signed by who sent it, and an empty one keeps the form open`() {
        val empty = decisions.submit(orgId, form("U-KATE", "  "))
        val sent = decisions.submit(orgId, form("U-KATE", " Use the company currency. "))
        val stranger = decisions.submit(orgId, form("U-GUEST", "Use the account currency."))

        assertThat(empty).isEqualTo(mapOf("response_action" to "errors", "errors" to mapOf(DecisionModal.BLOCK to "Write the decision first.")))
        assertThat(sent).isNull()
        assertThat(stranger?.get("errors")).isEqualTo(mapOf(DecisionModal.BLOCK to SlackDecisionsService.NOT_A_MEMBER))
        assertThat(posted).containsExactly("kate@acme.example" to "Use the company currency.")
    }
}
