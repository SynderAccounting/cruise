package com.synder.cruise.notifications.slack

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.slack.service.SlackAnswersService
import com.synder.cruise.notifications.slack.service.SlackEventRouterService
import com.synder.cruise.notifications.slack.service.SlackMessage
import com.synder.cruise.notifications.slack.service.SlackStatusRequestsService
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** Where an event Slack sends goes: a request for a status, or maybe an answer — each message once. */
class SlackEventRouterServiceTest {
    private val orgId = UUID.randomUUID()
    private val mapper = ObjectMapper()

    private val handled = mutableListOf<String>()
    private val slackAnswersService: SlackAnswersService =
        Mockito.mock(SlackAnswersService::class.java) { call ->
            if (call.method.name == "onEvent") handled += "answer:" + (call.arguments[1] as JsonNode)["text"].asText()
            null
        }
    private val slackStatusRequestsService: SlackStatusRequestsService =
        Mockito.mock(SlackStatusRequestsService::class.java) { call ->
            val message = call.arguments.getOrNull(1) as? SlackMessage
            when (call.method.name) {
                "word" -> (message?.plain == "status").also { if (it) handled += "word:${message?.text}" }
                "isWord" -> message?.plain == "status"
                "mention", "direct" -> {
                    handled += "${call.method.name}:${message?.text}"
                    null
                }
                else -> null
            }
        }
    private val slack = Mockito.mock(SlackClient::class.java).also { Mockito.`when`(it.botUserId()).thenReturn("UBOT") }
    private val router = SlackEventRouterService(slackAnswersService, slackStatusRequestsService, slack)

    private fun send(json: String) = router.onEvent(orgId, mapper.readTree(json))

    @Test
    fun `a mention and a direct message ask for a status`() {
        send("""{"type":"app_mention","channel":"C1","ts":"1.0","user":"U1","text":"<@UBOT> where?"}""")
        send("""{"type":"message","channel_type":"im","channel":"D1","ts":"1.0","user":"U1","text":"ACME-1"}""")

        assertThat(handled).containsExactly("mention:<@UBOT> where?", "direct:ACME-1")
    }

    @Test
    fun `a message mentioning Cruise is answered once, by its mention event — unless it is a reply that may answer a question`() {
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"1.0","user":"U1","text":"<@UBOT> status"}""")
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"2.0","thread_ts":"1.5","user":"U1","text":"<@UBOT> yes"}""")

        assertThat(handled).containsExactly("answer:<@UBOT> yes")
    }

    /** Slack sends the mention event of the same reply too, and that one answers with the status. */
    @Test
    fun `a reply that mentions Cruise with a status word is never an answer`() {
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"2.0","thread_ts":"1.5","user":"U1","text":"<@UBOT> status?"}""")

        assertThat(handled).isEmpty()
    }

    @Test
    fun `a status word is a request, anything else may be an answer, and a bot's message goes where it always went`() {
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"1.0","user":"U1","text":"status"}""")
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"2.0","thread_ts":"1.5","user":"U1","text":"the account one"}""")
        send("""{"type":"message","channel_type":"channel","channel":"C1","ts":"3.0","user":"U1","text":"from a bot","bot_id":"B1"}""")

        assertThat(handled).containsExactly("word:status", "answer:the account one", "answer:from a bot")
    }
}
