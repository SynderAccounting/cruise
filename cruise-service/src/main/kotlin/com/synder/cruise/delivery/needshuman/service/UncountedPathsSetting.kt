package com.synder.cruise.delivery.needshuman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * Refuses a value of [DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS] the growth guard could not use, saying why: one that is
 * not a JSON array of patterns, holds more than [CountedFiles.MAX_PATTERNS] of them, or holds one that could not work
 * ([CountedFiles.problemWith]). No value is taken: every file counts.
 */
@Component
class UncountedPathsSetting : SettingValidator {
    private val mapper = ObjectMapper()

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val patterns =
            runCatching { mapper.readTree(value) }.getOrNull()?.takeIf { it.isArray }
                ?: refuse("$KEY is a JSON array of patterns, like [\"*.lock\", \"migrations/\"]")
        if (patterns.size() > CountedFiles.MAX_PATTERNS) refuse("$KEY holds at most ${CountedFiles.MAX_PATTERNS} patterns")
        for (pattern in patterns) {
            if (!pattern.isTextual) refuse("$KEY holds patterns, each a text: $pattern is not one")
            CountedFiles.problemWith(pattern.asText())?.let { refuse("$KEY: \"${pattern.asText().trim()}\" $it") }
        }
        return value
    }

    private fun refuse(why: String): Nothing = throw IllegalArgumentException(why)

    private companion object {
        const val KEY = DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS
    }
}
