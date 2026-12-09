package com.synder.cruise.notifications

import com.fasterxml.jackson.databind.JsonNode

/**
 * `delivery.notifications`' `slackChannel`, read: whatever is left out is the default ([SlackChannelSettings]), and each part
 * that cannot be read is a [problem] — a refusal on a save, a warning on a read.
 */
internal object SlackChannelSettingsReader {
    /** The most words that may ask for the status. */
    const val MAX_STATUS_WORDS = 10

    /** One word: letters, digits and inner hyphens, at most 30 characters — no spaces, as it is the whole message. */
    private val WORD = Regex("""[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,29})""")

    fun read(
        node: JsonNode?,
        problem: (String) -> Unit,
    ): SlackChannelSettings {
        if (node == null || node.isNull) return SlackChannelSettings()
        if (!node.isObject) {
            problem("slackChannel must be an object")
            return SlackChannelSettings()
        }
        val defaults = SlackChannelSettings()
        val invite =
            node["invite"]?.takeIf { it.isArray }?.mapNotNull { role ->
                MentionRole.byName(role.asText()).also { if (it == null) problem("slackChannel.invite: no role ${role.asText()}") }
            } ?: defaults.invite
        return SlackChannelSettings(
            enabled = node["enabled"]?.asBoolean() ?: false,
            invite = invite.distinct(),
            answers = node["answers"]?.asBoolean() ?: true,
            visibility = visibility(node["visibility"], problem) ?: defaults.visibility,
            statusWords = statusWords(node["statusWords"], problem) ?: defaults.statusWords,
        )
    }

    private fun visibility(
        node: JsonNode?,
        problem: (String) -> Unit,
    ): ChannelVisibility? {
        if (node == null || node.isNull) return null
        val named = ChannelVisibility.entries.firstOrNull { it.name == node.asText() }
        if (named == null) problem("slackChannel.visibility must be one of ${ChannelVisibility.entries.joinToString(", ")}")
        return named
    }

    private fun statusWords(
        node: JsonNode?,
        problem: (String) -> Unit,
    ): List<String>? {
        if (node == null || node.isNull) return null
        if (!node.isArray || node.any { !it.isTextual }) {
            problem("slackChannel.statusWords must be a list of words")
            return null
        }
        val words = node.map { it.asText().trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        words.filterNot { WORD.matches(it) }.forEach { problem("slackChannel.statusWords: \"$it\" is not one word of letters and digits") }
        if (words.size > MAX_STATUS_WORDS) problem("slackChannel.statusWords holds at most $MAX_STATUS_WORDS words")
        return words.filter { WORD.matches(it) }.take(MAX_STATUS_WORDS)
    }
}
