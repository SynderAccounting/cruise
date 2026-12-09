package com.synder.cruise.notifications

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.delivery.service.noPersonalTokens
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.channels.JiraNotificationChannel
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.ObjectProvider
import org.springframework.web.server.ResponseStatusException

/**
 * `delivery.notifications`: the project's changes laid over the built-in messages when read, and checked whole when saved —
 * each refusal says what is wrong, so a typo never silently stops a message.
 */
class NotificationSettingsTest {
    private var stored = ""

    private val resolver: DeliverySettingsResolver =
        Mockito.mock(DeliverySettingsResolver::class.java) { call ->
            if (call.method.name == "getString" && call.arguments[0] == DeliverySettingKeys.NOTIFICATIONS) stored else call.arguments.getOrNull(1)
        }

    /** A registry with Jira in it: the check asks it which mentions Jira can make. */
    private val withJira: ObjectProvider<NotificationChannels> =
        @Suppress("UNCHECKED_CAST")
        (Mockito.mock(ObjectProvider::class.java) as ObjectProvider<NotificationChannels>).also {
            val jira = Mockito.mock(JiraClient::class.java)
            val links = Mockito.mock(TaskLinkRepository::class.java)
            val channel =
                JiraNotificationChannel(
                    jira,
                    links,
                    TaskJiraStatusService(jira, resolver, links),
                    MentionPeople(noPersonalTokens()),
                    connectedCredentials(),
                )
            Mockito.`when`(it.ifAvailable).thenReturn(NotificationChannels(listOf(channel)))
        }

    private val settings = NotificationSettings(resolver, ObjectMapper(), withJira)

    private fun saved(json: String): String = settings.validate(DeliverySettingKeys.NOTIFICATIONS, json)

    private fun refusal(json: String): String = (runCatching { saved(json) }.exceptionOrNull() as ResponseStatusException).reason.orEmpty()

    // ── Read ─────────────────────────────────────────────────────────────────────

    @Test
    fun `nothing stored is every channel on, the built-in messages and no Slack channel`() {
        val config = settings.config()

        assertThat(config.messages).isEqualTo(BuiltInMessages.ALL)
        assertThat(config.channelOn(ChannelIds.JIRA)).isTrue()
        assertThat(config.slackChannel.enabled).isFalse()
        assertThat(config.slackChannel.answers).isTrue()
        assertThat(config.slackChannel.visibility).isEqualTo(ChannelVisibility.PUBLIC)
        assertThat(config.slackChannel.statusWords).containsExactly("status", "info")
    }

    @Test
    fun `a built-in message's changes are laid over it, field by field, and its fixed channel stays`() {
        stored =
            """
            {"channels":{"GITHUB":false},
             "messages":[
               {"id":"pr-opened","text":"New PR {{prUrl}}","to":{"SLACK":{"via":"CHANNEL","mention":["OWNER"]}}},
               {"id":"qa-rework-finished","enabled":false},
               {"id":"prompt-changed","to":{"JIRA":{}}}
             ]}
            """.trimIndent()

        val config = settings.config()
        val pr = config.messages.single { it.id == "pr-opened" }
        val prompt = config.messages.single { it.id == "prompt-changed" }

        assertThat(config.channelOn(ChannelIds.GITHUB)).isFalse()
        assertThat(pr.text).isEqualTo("New PR {{prUrl}}")
        assertThat(pr.to).containsOnlyKeys(ChannelIds.SLACK)
        assertThat(pr.to.getValue(ChannelIds.SLACK)).isEqualTo(Destination(listOf(MentionRole.OWNER), SlackVia.CHANNEL))
        assertThat(config.messages.single { it.id == "qa-rework-finished" }.enabled).isFalse()
        assertThat(prompt.to).containsKeys(ChannelIds.JIRA, ChannelIds.SLACK)
        assertThat(config.messagesOn(EventType.QA_REWORK_FINISHED, null)).isEmpty()
    }

    @Test
    fun `a project's own message is read with its event, phases and channels`() {
        stored =
            """
            {"messages":[{"id":"c-review","event":"phase.approved","phases":["REVIEW"],
              "text":"{{issueKey}} approved by {{approver}}","to":{"SLACK":{"mention":["OWNER"]}}}],
             "slackChannel":{"enabled":true,"invite":["OWNER","ASSIGNEE"],"answers":false}}
            """.trimIndent()

        val config = settings.config()

        assertThat(config.messagesOn(EventType.PHASE_APPROVED, DeliveryPhase.REVIEW).map { it.id }).containsExactly("c-review")
        assertThat(config.messagesOn(EventType.PHASE_APPROVED, DeliveryPhase.PLAN)).isEmpty()
        assertThat(config.slackChannel).isEqualTo(SlackChannelSettings(true, listOf(MentionRole.OWNER, MentionRole.ASSIGNEE), false))
    }

    @Test
    fun `the task channel is private when the project says so, and asks for the status with the project's own words`() {
        stored = """{"slackChannel":{"enabled":true,"visibility":"PRIVATE","statusWords":[" Where ","state"]}}"""

        val channel = settings.config().slackChannel

        assertThat(channel.visibility).isEqualTo(ChannelVisibility.PRIVATE)
        assertThat(channel.statusWords).containsExactly("where", "state")
    }

    @Test
    fun `no words leave only a mention asking for the status`() {
        stored = """{"slackChannel":{"enabled":true,"statusWords":[]}}"""

        assertThat(settings.config().slackChannel.statusWords).isEmpty()
    }

    @Test
    fun `a value that cannot be read leaves the built-in messages in force`() {
        stored = "{not json"

        assertThat(settings.config()).isEqualTo(NotificationsConfig.DEFAULT)
    }

    // ── Save ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a valid value is kept as it is, and an empty one is no value`() {
        val json = """{"messages":[{"id":"pr-opened","enabled":false}]}"""

        assertThat(saved(json)).isEqualTo(json)
        assertThat(saved("  ")).isEmpty()
    }

    @Test
    fun `a task channel's visibility and status words are refused when they are not what Cruise takes`() {
        assertThat(refusal("""{"slackChannel":{"visibility":"SECRET"}}""")).contains("slackChannel.visibility")
        assertThat(refusal("""{"slackChannel":{"statusWords":"status"}}""")).contains("slackChannel.statusWords")
        assertThat(refusal("""{"slackChannel":{"statusWords":["two words"]}}""")).contains("two words")
        assertThat(refusal("""{"slackChannel":{"statusWords":[7]}}""")).contains("slackChannel.statusWords")
        val many = (1..11).joinToString(",") { "\"w$it\"" }
        assertThat(refusal("""{"slackChannel":{"statusWords":[$many]}}""")).contains("at most 10")
    }

    @Test
    fun `every mistake is refused, saying what it is`() {
        assertThat(refusal("[1]")).contains("must be a JSON object")
        assertThat(refusal("""{"messages":[{"id":"c-1","event":"task.exploded","text":"x","to":{"JIRA":{}}}]}"""))
            .contains("no event Cruise knows")
        assertThat(refusal("""{"messages":[{"id":"c-1","event":"pr.opened","text":"{{repo}} {{colour}}","to":{"JIRA":{}}}]}"""))
            .contains("{{colour}}")
            .contains("{{prUrl}}")
        assertThat(refusal("""{"messages":[{"id":"c-1","event":"pr.opened","text":"x","to":{}}]}""")).contains("goes to no channel")
        assertThat(refusal("""{"messages":[{"id":"oops","event":"pr.opened","text":"x","to":{"JIRA":{}}}]}""")).contains("neither a built-in")
        assertThat(refusal("""{"messages":[{"id":"pr-opened","event":"qa.verdict"}]}""")).contains("is sent on pr.opened")
        assertThat(refusal("""{"messages":[{"id":"pr-opened","phases":["REVIEW"]}]}""")).contains("is not a phase's event")
        assertThat(refusal("""{"messages":[{"id":"pr-opened"},{"id":"pr-opened"}]}""")).contains("is there twice")
        assertThat(refusal("""{"messages":[{"id":"pr-opened","to":{"JIRA":{"mention":["OWNER"]}}}]}""")).contains("Jira cannot mention task owner")
        assertThat(refusal("""{"messages":[{"id":"pr-opened","text":"${"x".repeat(NotificationSettings.MAX_TEXT + 1)}"}]}"""))
            .contains("longer than")
    }

    @Test
    fun `a question must stay where its answer is read`() {
        assertThat(refusal("""{"messages":[{"id":"research-question","to":{"SLACK":{}}}]}""")).contains("asks a question")
        assertThat(refusal("""{"channels":{"JIRA":false}}""")).contains("asks a question")
        // The task's Slack channel, counting replies, is a place answers are read.
        assertThat(
            saved(
                """{"slackChannel":{"enabled":true},"channels":{"JIRA":false},
                   "messages":[{"id":"research-question","to":{"SLACK":{}}},{"id":"qa-question","to":{"SLACK":{"via":"CHANNEL"}}}]}""",
            ),
        ).isNotEmpty()
        assertThat(refusal("""{"slackChannel":{"enabled":true},"messages":[{"id":"research-question","to":{"SLACK":{"via":"DM"}}}]}"""))
            .contains("asks a question")
    }

    @Test
    fun `other settings pass the check untouched`() {
        assertThat(settings.validate(DeliverySettingKeys.JIRA_SYNC_LABEL, "{not json")).isEqualTo("{not json")
    }

    @Test
    fun `a text uses only the names its event carries`() {
        assertThat(MessageTemplate.unknown("{{issueKey}} {{ repo }} {{x}}", EventType.PR_OPENED)).containsExactly("x")
        assertThat(MessageTemplate.render("{{issueKey}}: {{ repo }}{{x}}", mapOf("issueKey" to "ACME-1", "repo" to "api"))).isEqualTo("ACME-1: api")
    }

    @Test
    fun `every built-in text uses only its event's names, and the catalog's ids are unique`() {
        BuiltInMessages.ALL.forEach { assertThat(MessageTemplate.unknown(it.text, it.event)).describedAs(it.id).isEmpty() }
        assertThat(EventType.entries.map { it.id }).doesNotHaveDuplicates()
        assertThat(BuiltInMessages.ALL.map { it.id }).doesNotHaveDuplicates()
    }

    @Test
    fun `the check never fails a reading that has no channels to ask`() {
        val bare = NotificationSettings(resolver, ObjectMapper(), noChannels())

        assertThat(bare.validate(DeliverySettingKeys.NOTIFICATIONS, """{"messages":[{"id":"pr-opened","to":{"TELEGRAM":{"mention":["OWNER"]}}}]}"""))
            .isNotEmpty()
        assertThatThrownBy { bare.validate(DeliverySettingKeys.NOTIFICATIONS, "{") }.isInstanceOf(ResponseStatusException::class.java)
    }
}
