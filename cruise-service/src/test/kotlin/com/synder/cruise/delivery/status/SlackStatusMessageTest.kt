package com.synder.cruise.delivery.status

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.notifications.slack.status.SlackStatusMessage
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A task's status as Slack shows it: lines in Slack's markup, buttons, and no mention of anybody. */
class SlackStatusMessageTest {
    private val mapper = ObjectMapper()
    private val taskId = UUID.randomUUID()

    private val status =
        TaskStatus(
            taskId = taskId,
            issueKey = "ACME-142",
            title = "Refund memo <draft>",
            phase = DeliveryPhase.REVIEW,
            state = TaskState.WAITING,
            since = Instant.parse("2026-12-09T10:42:00Z"),
            pullRequests = listOf(PullRequestLine("core", 8120, "https://github.com/acme/core/pull/8120", 1, 2, 3, 10, "SUCCESS", "open", false)),
            stops = listOf("The pull request grew past its plan: <@U123> said so."),
            question = null,
            waitingOn = "reviewers, who approve the pull request in GitHub",
            next = DeliveryPhase.PREPARATION,
            cruiseUrl = "https://cruise.example/delivery/ACME-142",
            jiraUrl = "https://acme.atlassian.net/browse/ACME-142",
        )

    @Test
    fun `the status says the phase, the pull request, the stop, who it waits on and what comes next`() {
        val body = SlackStatusMessage.body(status)

        assertThat(body.lines())
            .containsExactly(
                "*<https://cruise.example/delivery/ACME-142|ACME-142>* · Review · waiting for people · since <!date^1796812920^{date_short_pretty} {time}|2026-12-09T10:42:00Z>",
                "Refund memo &lt;draft&gt;",
                "• <https://github.com/acme/core/pull/8120|core #8120>: 1 of 2 approvals · review round 3/10 · CI passing",
                "• Stopped: The pull request grew past its plan: &lt;@U123&gt; said so.",
                "• Waiting on: reviewers, who approve the pull request in GitHub",
                "• Next: Preparation",
            )
        assertThat(SlackStatusMessage.summary(status)).isEqualTo("ACME-142 · Review · waiting for people")
    }

    @Test
    fun `the pinned status of a Jira task has the decision button and says how to ask for it`() {
        val blocks = mapper.readTree(SlackStatusMessage.blocks(status, pinned = true, mapper = mapper, words = listOf("status", "info")))

        val buttons = blocks[1]["elements"]
        assertThat(buttons.map { it["text"]["text"].asText() }).containsExactly("Open in Cruise", "Open in Jira", "Post decision to Jira")
        assertThat(buttons[2]["action_id"].asText()).isEqualTo(SlackStatusMessage.DECISION_ACTION)
        assertThat(buttons[2]["value"].asText()).isEqualTo(taskId.toString())
        assertThat(blocks[2]["elements"][0]["text"].asText()).contains("mention Cruise, or post *status*")
    }

    @Test
    fun `a reply has no decision button, and a task with no Jira issue none either`() {
        val reply = mapper.readTree(SlackStatusMessage.blocks(status, pinned = false, mapper = mapper))
        val noJira = mapper.readTree(SlackStatusMessage.blocks(status.copy(jiraUrl = null), pinned = true, mapper = mapper))

        assertThat(reply[1]["elements"].map { it["text"]["text"].asText() }).containsExactly("Open in Cruise", "Open in Jira")
        assertThat(reply.size()).isEqualTo(2)
        assertThat(noJira[1]["elements"].map { it["text"]["text"].asText() }).containsExactly("Open in Cruise")
    }

    @Test
    fun `a merged pull request says only that`() {
        val merged = status.copy(pullRequests = listOf(status.pullRequests.single().copy(state = "merged")))

        assertThat(SlackStatusMessage.body(merged)).contains("• <https://github.com/acme/core/pull/8120|core #8120>: merged")
    }
}
