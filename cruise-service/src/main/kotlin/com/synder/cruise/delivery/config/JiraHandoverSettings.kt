package com.synder.cruise.delivery.config

import com.synder.cruise.settings.service.SettingValidator
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

/**
 * The QA hand-over's switch and its two Jira fields, from Settings. A Jira that has no such custom fields — most of them —
 * switches the hand-over off, or one field of it; the step then writes nothing there, and with nothing to write it does
 * not run: approving Review moves the task on at once.
 *
 * Also the check those two settings pass before they are stored: a custom field id, or `off`. Nothing else, so a typo is
 * refused instead of failing every hand-over, and no setting can point the hand-over at the description or the summary.
 */
@Component
class JiraHandoverSettings(
    private val settings: DeliverySettingsResolver,
) : SettingValidator {
    /** What the hand-over writes now; [HandoverFields.OFF] while it is switched off or both fields are. */
    fun fields(): HandoverFields {
        if (!settings.getBoolean(DeliverySettingKeys.QA_HANDOVER_ENABLED, false)) return HandoverFields.OFF
        return HandoverFields(
            HandoverField.entries
                .mapNotNull { field -> fieldId(settings.getString(field.settingKey, OFF))?.let { field to it } }
                .toMap(),
        )
    }

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (HandoverField.entries.none { it.settingKey == key }) return value
        val trimmed = value.trim()
        return when {
            trimmed.isEmpty() || trimmed.equals(OFF, ignoreCase = true) -> OFF
            CUSTOM_FIELD.matches(trimmed) -> trimmed
            else -> throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "\"$trimmed\" is not a Jira custom field for $key — use an id like customfield_10000, or off",
            )
        }
    }

    companion object {
        const val OFF = "off"
        private val CUSTOM_FIELD = Regex("""customfield_\d+""")

        /** A stored value as a field id; null for `off` — and for anything the check above would not have stored. */
        fun fieldId(raw: String?): String? = raw?.trim()?.takeIf { CUSTOM_FIELD.matches(it) }
    }
}
