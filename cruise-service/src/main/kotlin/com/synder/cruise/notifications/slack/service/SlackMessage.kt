package com.synder.cruise.notifications.slack.service

import com.fasterxml.jackson.databind.JsonNode

/**
 * A person's message Slack sent Cruise — a `message` event, or an `app_mention` when it names Cruise — and never a bot's, an
 * edit or another subtype.
 */
data class SlackMessage(
    /** `message` or `app_mention`. */
    val type: String,
    val channel: String,
    /** `channel`, `group`, `im` or `mpim`; null on an `app_mention`, which comes from channels only. */
    val channelType: String?,
    val ts: String,
    /** The thread it is a reply in; null for a message of the channel itself. */
    val threadTs: String?,
    val user: String,
    val text: String,
) {
    val inThread: Boolean get() = threadTs != null

    /** Written to Cruise alone, in its direct messages. */
    val direct: Boolean get() = channelType == "im"

    /** The thread a reply to it goes in: the one it is in, else its own. */
    val replyTs: String get() = threadTs ?: ts

    /** Whether it mentions the Slack user [userId]. */
    fun mentions(userId: String?): Boolean = userId != null && (text.contains("<@$userId>") || text.contains("<@$userId|"))

    /** Its words without the people it mentions, in lower case, without what ends a question: what a status word is matched on. */
    val plain: String get() =
        MENTION
            .replace(text, " ")
            .trim()
            .trimEnd('?', '!', '.')
            .trim()
            .lowercase()

    companion object {
        const val APP_MENTION = "app_mention"

        private val MENTION = Regex("""<@[A-Z0-9]+(?:\|[^>]*)?>""")
        private val KEY = Regex("""(?<![A-Za-z0-9])([A-Za-z][A-Za-z0-9_]*-[0-9]+)(?![A-Za-z0-9])""")

        /** [event] as a person's message, or null: no message, a bot's, an edit or another subtype, or one with no text. */
        fun of(event: JsonNode): SlackMessage? {
            val type = event["type"]?.asText()
            if (type != "message" && type != APP_MENTION) return null
            if (event.hasNonNull("subtype") || event.hasNonNull("bot_id")) return null
            val ts = event["ts"]?.asText() ?: return null
            val channel = event["channel"]?.asText() ?: return null
            val user = event["user"]?.asText() ?: return null
            val text = event["text"]?.asText()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val thread = event["thread_ts"]?.asText()?.takeIf { it != ts }
            return SlackMessage(type, channel, event["channel_type"]?.asText(), ts, thread, user, text)
        }

        /** The first task key [text] names, in upper case — `acme-142` is ACME-142 — or null. */
        fun keyIn(text: String): String? =
            KEY
                .find(MENTION.replace(text, " "))
                ?.groupValues
                ?.get(1)
                ?.uppercase()
    }
}
