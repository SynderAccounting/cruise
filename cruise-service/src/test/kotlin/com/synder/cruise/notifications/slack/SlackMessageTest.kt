package com.synder.cruise.notifications.slack

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.notifications.slack.service.SlackMessage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What a person wrote to Cruise in Slack, as an event brings it: where, in which thread, and the words a status word is. */
class SlackMessageTest {
    private val mapper = ObjectMapper()

    private fun event(json: String) = SlackMessage.of(mapper.readTree(json))

    @Test
    fun `a person's message is read with its channel, its thread and its words`() {
        val reply =
            event(
                """{"type":"message","channel":"C1","channel_type":"channel","ts":"2.0","thread_ts":"1.0","user":"U1","text":"<@UBOT> Status?"}""",
            )!!

        assertThat(reply.inThread).isTrue()
        assertThat(reply.replyTs).isEqualTo("1.0")
        assertThat(reply.plain).isEqualTo("status")
        assertThat(reply.mentions("UBOT")).isTrue()
        assertThat(reply.mentions("UOTHER")).isFalse()
        assertThat(reply.direct).isFalse()
    }

    @Test
    fun `a message of the channel itself is its own thread, and a direct one is said so`() {
        val top = event("""{"type":"message","channel":"D1","channel_type":"im","ts":"1.0","thread_ts":"1.0","user":"U1","text":"acme-142"}""")!!

        assertThat(top.inThread).isFalse()
        assertThat(top.replyTs).isEqualTo("1.0")
        assertThat(top.direct).isTrue()
    }

    @Test
    fun `a bot's message, an edit and one with no words are nobody's`() {
        assertThat(event("""{"type":"message","channel":"C1","ts":"1.0","user":"U1","text":"x","bot_id":"B1"}""")).isNull()
        assertThat(event("""{"type":"message","subtype":"message_changed","channel":"C1","ts":"1.0","user":"U1","text":"x"}""")).isNull()
        assertThat(event("""{"type":"message","channel":"C1","ts":"1.0","user":"U1","text":"  "}""")).isNull()
        assertThat(event("""{"type":"reaction_added","channel":"C1","ts":"1.0","user":"U1","text":"x"}""")).isNull()
    }

    @Test
    fun `a task's key is found in any case, mentions aside`() {
        assertThat(SlackMessage.keyIn("<@UBOT> where is acme-142?")).isEqualTo("ACME-142")
        assertThat(SlackMessage.keyIn("see https://acme.atlassian.net/browse/ACME-7 please")).isEqualTo("ACME-7")
        assertThat(SlackMessage.keyIn("<@UBOT> status")).isNull()
    }
}
