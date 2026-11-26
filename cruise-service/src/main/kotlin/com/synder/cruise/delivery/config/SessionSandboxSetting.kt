package com.synder.cruise.delivery.config

import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The session sandbox's switch ([DeliverySettingKeys.SESSION_SANDBOX]): `off` or `on`, in any case — anything else is
 * refused when it is saved ([validate]); saved empty, or written some other way unreadable, it reads as off ([isOn]).
 */
@Component
class SessionSandboxSetting : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val mode = value.trim().lowercase()
        require(mode == OFF || mode == ON) { "$KEY is off or on — not \"${value.trim().take(SHOWN)}\"" }
        return mode
    }

    companion object {
        private const val KEY = DeliverySettingKeys.SESSION_SANDBOX
        const val OFF = "off"
        const val ON = "on"

        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        /** Whether the sandbox is on now: only `on` is; off, empty or anything unreadable is off. */
        fun isOn(settings: DeliverySettingsResolver): Boolean = settings.getString(KEY, OFF).trim().equals(ON, ignoreCase = true)
    }
}
