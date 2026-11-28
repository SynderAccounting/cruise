package com.synder.cruise.delivery.github

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The project's GitHub intake settings, read with their defaults: whether it runs, the label that puts an issue in
 * it, and which label makes which task type. Checks the label map as it is saved.
 */
@Component
class GitHubIntakeSettings(
    private val settings: DeliverySettingsResolver,
) : SettingValidator {
    fun enabled(): Boolean = settings.getBoolean(DeliverySettingKeys.GITHUB_INTAKE_ENABLED, false)

    /** The label an issue needs; null when none is set — then every open issue of the project's repositories is taken. */
    fun label(): String? = settings.getString(DeliverySettingKeys.GITHUB_INTAKE_LABEL, "").trim().takeIf { it.isNotEmpty() }

    /** The type an issue with [labels] becomes: the first of its labels the map names, else a Task. */
    fun typeOf(labels: List<String>): String {
        val byLabel =
            settings
                .getStringMap(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, DEFAULT_TYPE_LABELS)
                .mapKeys { it.key.trim().lowercase() }
        return labels.firstNotNullOfOrNull { byLabel[it.trim().lowercase()]?.trim()?.takeIf { type -> type.isNotEmpty() } } ?: DEFAULT_TYPE
    }

    override fun validate(
        key: String,
        value: String,
    ): String =
        when (key) {
            DeliverySettingKeys.GITHUB_INTAKE_LABEL -> value.trim()
            DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS -> {
                if (value.isNotBlank()) {
                    val tree = runCatching { MAPPER.readTree(value) }.getOrNull()
                    require(tree != null && tree.isObject && tree.properties().all { it.value.isTextual }) {
                        "Label to type, as a JSON object of texts: {\"bug\": \"Bug\"}"
                    }
                }
                value.trim()
            }
            else -> value
        }

    companion object {
        const val DEFAULT_TYPE = "Task"
        val DEFAULT_TYPE_LABELS = mapOf("bug" to "Bug")
        private val MAPPER = ObjectMapper()
    }
}
