package com.synder.cruise.notifications

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.settings.service.SettingValidator
import mu.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * `delivery.notifications` read and checked. The stored value holds the project's changes only: switches of channels, a
 * built-in message's changed fields under its id, the project's own messages (`c-…`), the Slack channel. Read, it is laid
 * over [BuiltInMessages]; a part that cannot be read is left out and logged, never failing a message. Saved, it is checked
 * whole ([validate]): a refusal says what is wrong.
 */
@Component
class NotificationSettings(
    private val settings: DeliverySettingsResolver,
    private val mapper: ObjectMapper,
    /** Lazily: the settings' validators are made before the channels the check asks about. */
    private val channels: ObjectProvider<NotificationChannels>,
) : SettingValidator {
    /** The open project's notifications. */
    fun config(): NotificationsConfig {
        val raw = settings.getString(DeliverySettingKeys.NOTIFICATIONS, "").trim()
        if (raw.isEmpty()) return NotificationsConfig.DEFAULT
        return try {
            parse(raw, strict = false)
        } catch (e: Exception) {
            logger.warn { "${DeliverySettingKeys.NOTIFICATIONS} cannot be read, the built-in messages apply: ${e.message}" }
            NotificationsConfig.DEFAULT
        }
    }

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.NOTIFICATIONS) return value
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        try {
            parse(trimmed, strict = true)
        } catch (e: Refused) {
            throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, e.message)
        }
        return trimmed
    }

    /** Thrown by a strict read: what is wrong, in a sentence for the person saving. */
    private class Refused(
        message: String,
    ) : RuntimeException(message)

    private fun parse(
        raw: String,
        strict: Boolean,
    ): NotificationsConfig {
        val problem = { why: String -> if (strict) throw Refused(why) else logger.warn { "${DeliverySettingKeys.NOTIFICATIONS}: $why — left out" } }
        val root =
            try {
                mapper.readTree(raw)
            } catch (e: Exception) {
                throw Refused("Notifications is not JSON: ${e.message?.lineSequence()?.firstOrNull()}")
            }
        if (root == null || !root.isObject) throw Refused("Notifications must be a JSON object")

        val switches =
            root["channels"]
                ?.takeIf { it.isObject }
                ?.properties()
                ?.mapNotNull { (id, on) ->
                    if (on.isBoolean) id to on.asBoolean() else null.also { problem("channels.$id must be true or false") }
                }?.toMap()
                .orEmpty()
        val slackChannel = slackChannel(root["slackChannel"], problem)

        val entries = root["messages"]?.takeIf { it.isArray }?.toList().orEmpty()
        if (entries.size > MAX_MESSAGES) problem("No more than $MAX_MESSAGES messages")
        val overrides = mutableMapOf<String, NotificationMessage>()
        val custom = mutableListOf<NotificationMessage>()
        for (entry in entries) {
            val id = entry["id"]?.asText()?.trim().orEmpty()
            if (id.isEmpty()) {
                problem("A message has no id")
                continue
            }
            if (id in overrides || custom.any { it.id == id }) {
                problem("Message $id is there twice")
                continue
            }
            val builtIn = BuiltInMessages.byId(id)
            val message =
                if (builtIn != null) {
                    overridden(builtIn, entry, problem)
                } else {
                    own(id, entry, problem)
                } ?: continue
            if (builtIn != null) overrides[id] = message else custom += message
        }
        val config =
            NotificationsConfig(
                switches = switches,
                messages = BuiltInMessages.ALL.map { overrides[it.id] ?: it } + custom,
                slackChannel = slackChannel,
            )
        config.messages.filter { it.enabled && it.event.question != null && !config.readsAnswers(it.to) }.forEach {
            problem(
                "\"${it.event.title}\" asks a question: send it to Jira, or to the task's Slack channel with answers counted, so the answer can be read",
            )
        }
        return config
    }

    private fun slackChannel(
        node: JsonNode?,
        problem: (String) -> Unit,
    ): SlackChannelSettings {
        if (node == null || node.isNull) return SlackChannelSettings()
        if (!node.isObject) {
            problem("slackChannel must be an object")
            return SlackChannelSettings()
        }
        val invite =
            node["invite"]?.takeIf { it.isArray }?.mapNotNull { role ->
                MentionRole.byName(role.asText()).also { if (it == null) problem("slackChannel.invite: no role ${role.asText()}") }
            } ?: SlackChannelSettings().invite
        return SlackChannelSettings(
            enabled = node["enabled"]?.asBoolean() ?: false,
            invite = invite.distinct(),
            answers = node["answers"]?.asBoolean() ?: true,
        )
    }

    /** A built-in message with the project's changes; its fixed channels stay as they are. */
    private fun overridden(
        builtIn: NotificationMessage,
        entry: JsonNode,
        problem: (String) -> Unit,
    ): NotificationMessage? {
        entry["event"]?.asText()?.takeIf { it != builtIn.event.id }?.let {
            problem("Message ${builtIn.id} is sent on ${builtIn.event.id}, not on $it")
            return null
        }
        val text = entry["text"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() } ?: builtIn.text
        if (!textFits(builtIn.id, builtIn.event, text, problem)) return null
        val to =
            entry["to"]?.let { destinations(builtIn.id, it, problem) ?: return null }?.let { changed ->
                changed + builtIn.to.filterKeys { it in builtIn.fixed }
            } ?: builtIn.to
        return builtIn.copy(
            text = text,
            to = to,
            enabled = entry["enabled"]?.asBoolean() ?: builtIn.enabled,
            phases = phases(builtIn.id, builtIn.event, entry["phases"], problem) ?: return null,
        )
    }

    /** The project's own message. */
    private fun own(
        id: String,
        entry: JsonNode,
        problem: (String) -> Unit,
    ): NotificationMessage? {
        if (!CUSTOM_ID.matches(id)) {
            problem("$id is neither a built-in message nor one of the project's own (c-…)")
            return null
        }
        val event = entry["event"]?.asText()?.let { EventType.byId(it) }
        if (event == null) {
            problem("Message $id is sent on no event Cruise knows: ${entry["event"]?.asText()}")
            return null
        }
        val text = entry["text"]?.asText()?.takeIf { it.isNotBlank() }
        if (text == null) {
            problem("Message $id has no text")
            return null
        }
        if (!textFits(id, event, text, problem)) return null
        val to = destinations(id, entry["to"], problem) ?: return null
        val enabled = entry["enabled"]?.asBoolean() ?: true
        if (enabled && to.isEmpty()) {
            problem("Message $id goes to no channel")
            return null
        }
        return NotificationMessage(
            id = id,
            event = event,
            text = text,
            to = to,
            enabled = enabled,
            phases = phases(id, event, entry["phases"], problem) ?: return null,
        )
    }

    private fun textFits(
        id: String,
        event: EventType,
        text: String,
        problem: (String) -> Unit,
    ): Boolean {
        if (text.length > MAX_TEXT) {
            problem("The text of message $id is longer than $MAX_TEXT characters")
            return false
        }
        val unknown = MessageTemplate.unknown(text, event)
        if (unknown.isNotEmpty()) {
            problem(
                "The text of message $id uses ${unknown.joinToString { "{{$it}}" }}, which \"${event.title}\" does not carry — " +
                    "it has ${event.fields.joinToString { "{{$it}}" }}",
            )
            return false
        }
        return true
    }

    private fun destinations(
        id: String,
        node: JsonNode?,
        problem: (String) -> Unit,
    ): Map<String, Destination>? {
        if (node == null || node.isNull) return emptyMap()
        if (!node.isObject) {
            problem("to of message $id must be an object of channels")
            return null
        }
        val registry = channels.ifAvailable
        return node.properties().associate { (channel, value) ->
            val known = registry?.byId(channel)
            val mention =
                value["mention"]
                    ?.takeIf { it.isArray }
                    ?.mapNotNull { role ->
                        val parsed = MentionRole.byName(role.asText())
                        when {
                            parsed == null -> null.also { problem("Message $id mentions ${role.asText()}, which is no role") }
                            known != null && parsed !in known.roles ->
                                null.also { problem("${known.title} cannot mention ${parsed.label.lowercase()} (message $id)") }
                            else -> parsed
                        }
                    }?.distinct()
                    .orEmpty()
            val via =
                value["via"]?.asText()?.let { text ->
                    SlackVia.entries.firstOrNull { it.name == text } ?: null.also { problem("Message $id: via is CHANNEL or DM, not $text") }
                }
            channel to Destination(mention = mention, via = via)
        }
    }

    private fun phases(
        id: String,
        event: EventType,
        node: JsonNode?,
        problem: (String) -> Unit,
    ): Set<DeliveryPhase>? {
        if (node == null || node.isNull) return emptySet()
        if (!event.byPhase) {
            problem("Message $id: \"${event.title}\" is not a phase's event, so it has no phases")
            return null
        }
        return node
            .mapNotNull { phase ->
                DeliveryPhase.entries.firstOrNull { it.name == phase.asText() }
                    ?: null.also { problem("Message $id: no phase ${phase.asText()}") }
            }.toSet()
    }

    companion object {
        const val MAX_MESSAGES = 100
        const val MAX_TEXT = 2_000
        private val CUSTOM_ID = Regex("""c-[A-Za-z0-9-]{1,40}""")
    }
}
