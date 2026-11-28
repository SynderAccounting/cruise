package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import java.util.regex.PatternSyntaxException
import org.springframework.stereotype.Component

/**
 * The values of [DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS] — what a Claude run prints when its subscription's or
 * its API key's credit or usage ran out — and, of [DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS] and
 * [DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS] — what a run that signs in with an API key prints when the key was
 * refused, or when the CLI stopped retrying its rate limit — and of [DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS] —
 * what a run that signs in with a subscription's token prints when the token was refused ([ClaudeCreditWatch]). Each is a
 * JSON array of regular expressions. One that Java cannot compile is refused when it is saved ([validate]), and skipped —
 * with a WARN — when a row written some other way holds one ([compile]): the other patterns still count. Saved empty,
 * nothing of its kind is ever paused.
 */
@Component
class ClaudeCreditPatterns : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key !in KEYS || value.isBlank()) return value
        val patterns =
            parse(value)
                ?: throw IllegalArgumentException("$key is a JSON array of regular expressions, such as [\"(?i)credit balance is too low\"]")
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
        private const val KEY = DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS

        /** Every setting of Claude's patterns: the credit's, an API key's refusal and rate limit, and a subscription token's refusal. */
        val KEYS =
            setOf(
                KEY,
                DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS,
                DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS,
                DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS,
            )
        private val mapper = ObjectMapper()

        /** The strings of [value], a JSON array of strings; null when it is anything else. */
        fun parse(value: String): List<String>? {
            val node =
                try {
                    mapper.readTree(value)
                } catch (_: Exception) {
                    return null
                }
            if (node == null || !node.isArray || !node.all { it.isTextual }) return null
            return node.map { it.asText() }
        }

        /** [value]'s patterns, of the credit's setting, compiled ([compile]). */
        fun compile(
            value: String,
            warn: (String) -> Unit,
        ): List<Regex> = compile(value, KEY, warn)

        /**
         * [value]'s patterns — of setting [key] — compiled; [warn] hears of a value that is no array of strings, or of a
         * pattern that does not compile.
         */
        fun compile(
            value: String,
            key: String,
            warn: (String) -> Unit,
        ): List<Regex> {
            if (value.isBlank()) return emptyList()
            val patterns =
                parse(value)
                    ?: return emptyList<Regex>().also {
                        warn("$key is not a JSON array of strings; no Claude run is watched for ${if (key == KEY) "its credit" else "what it names"}")
                    }
            return patterns.mapNotNull { pattern ->
                try {
                    Regex(pattern)
                } catch (e: PatternSyntaxException) {
                    warn("$key: \"$pattern\" is not a regular expression (${e.description}) — skipped")
                    null
                }
            }
        }
    }
}
