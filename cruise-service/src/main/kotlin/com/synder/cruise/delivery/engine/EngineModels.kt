package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The model names Model per phase offers for each engine: the platform's settings [DeliverySettingKeys.CLAUDE_MODELS],
 * [DeliverySettingKeys.CODEX_MODELS] and [DeliverySettingKeys.GEMINI_MODELS], a JSON array of names each. A vendor adds
 * and retires models as it pleases, so the names are settings a platform administrator edits — Platform settings →
 * Execution & paths — and no release carries any: an engine with nothing set offers none, and its field still takes
 * whatever name is typed. They are suggestions only; nothing checks a session's model against them.
 *
 * Saved, a list is tidied ([validate]): names trimmed, empty ones and repeats dropped. A value that is no array of names
 * is refused, saying what one looks like.
 */
@Component
class EngineModels(
    private val settings: DeliverySettingsResolver,
) : SettingValidator {
    /** The names offered for [engine], in the order they were saved; none while its setting is empty. */
    fun of(engine: AgentEngine): List<String> = settings.getList(engine.modelsSetting, emptyList()).let(::tidy)

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key !in KEYS || value.isBlank()) return value
        val names = parse(value) ?: throw IllegalArgumentException("$key is a JSON array of model names, such as [\"model-a\", \"model-b\"]")
        return mapper.writeValueAsString(tidy(names))
    }

    companion object {
        val KEYS = setOf(DeliverySettingKeys.CLAUDE_MODELS, DeliverySettingKeys.CODEX_MODELS, DeliverySettingKeys.GEMINI_MODELS)
        private val mapper = ObjectMapper()

        private fun tidy(names: List<String>): List<String> = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        /** The strings of [value], a JSON array of strings; null when it is anything else. */
        private fun parse(value: String): List<String>? {
            val node =
                try {
                    mapper.readTree(value)
                } catch (_: Exception) {
                    return null
                }
            if (node == null || !node.isArray || !node.all { it.isTextual }) return null
            return node.map { it.asText() }
        }
    }
}
