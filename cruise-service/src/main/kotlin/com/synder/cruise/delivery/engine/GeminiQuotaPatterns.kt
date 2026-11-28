package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import java.util.regex.PatternSyntaxException
import org.springframework.stereotype.Component

/**
 * The value of [DeliverySettingKeys.GEMINI_QUOTA_PATTERNS] — what a Gemini run prints when Google refuses a call because a
 * quota of the key's or the account's plan is reached. A JSON array of regular expressions, as Claude's patterns are
 * ([ClaudeCreditPatterns]): one that Java cannot compile is refused when it is saved ([validate]), and skipped — with a
 * WARN — when a row written some other way holds one ([compile]). Saved empty, no line is taken for a quota's, and a run's
 * log holds the CLI's own words alone, as before.
 *
 * A match changes nothing of the run — the CLI retries a quota by itself. It is what the portal's own words go by: a
 * session's log and a chat say what the lines mean and what to do ([SAID_IN_LOG], [STOPPED_ON_IT], [saidInChat]).
 */
@Component
class GeminiQuotaPatterns : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val patterns =
            ClaudeCreditPatterns.parse(value)
                ?: throw IllegalArgumentException("$key is a JSON array of regular expressions, such as [\"(?i)exceeded your current quota\"]")
        patterns.forEach { pattern ->
            try {
                Regex(pattern)
            } catch (e: PatternSyntaxException) {
                throw IllegalArgumentException("$key: \"$pattern\" is not a regular expression — ${e.description}")
            }
        }
        return value
    }

    companion object {
        private const val KEY = DeliverySettingKeys.GEMINI_QUOTA_PATTERNS

        /** Where an organization's manager sets Gemini's key. */
        private const val KEYS_PAGE = "Organization settings → Connections → AI Engine API"

        /** [value]'s patterns compiled; [warn] hears of a value that is no array of strings, or of a pattern that does not compile. */
        fun compile(
            value: String,
            warn: (String) -> Unit,
        ): List<Regex> {
            if (value.isBlank()) return emptyList()
            val patterns =
                ClaudeCreditPatterns.parse(value)
                    ?: return emptyList<Regex>().also { warn("$KEY is not a JSON array of strings; no Gemini line is taken for a quota's") }
            return patterns.mapNotNull { pattern ->
                try {
                    Regex(pattern)
                } catch (e: PatternSyntaxException) {
                    warn("$KEY: \"$pattern\" is not a regular expression (${e.description}) — skipped")
                    null
                }
            }
        }

        /** A session's log, once, after the first line of a run that one of the patterns matches. */
        const val SAID_IN_LOG =
            "--- Gemini's quota is reached: Google limits how much this key or account may use, and refused a call. " +
                "The CLI waits and tries again by itself — nothing to do while the session goes on. ---"

        /** A session's log when the run ended, or failed, with a quota's refusal the last thing its CLI reported. */
        const val STOPPED_ON_IT =
            "--- The session stopped on Gemini's quota, not on its work. Start it again later, or set a Gemini key whose " +
                "Google plan allows more in $KEYS_PAGE. ---"

        /** A chat, once a turn, before what Google said ([said], already tidied): the turn had no reply for this reason. */
        fun saidInChat(said: String): String =
            "Gemini's quota is reached: Google limits how much this key or account may use. Send the message again later, or " +
                "set a Gemini key whose Google plan allows more in $KEYS_PAGE. Google said: $said"
    }
}
