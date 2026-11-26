package com.synder.cruise.delivery.config

import com.synder.cruise.settings.service.SettingValidator
import java.time.Duration
import org.springframework.stereotype.Component

/**
 * The wall clock of an agent session ([DeliverySettingKeys.SESSION_MAX_MINUTES]), counted from each start of the session —
 * a watchdog restart or a restart of the portal starts it over: a whole number of minutes from 0, where 0 is no limit — anything else is refused when it is saved ([validate]); saved empty, or written some other way unreadable,
 * it reads as [DEFAULT_MINUTES] ([of]). The idle watchdog stops a session that prints nothing; this one stops a session
 * that never stops printing — an agent in a loop, a build that runs for ever — which the idle watchdog never sees.
 */
@Component
class SessionTimeLimit : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val minutes =
            value.trim().toLongOrNull()?.takeIf { it >= 0 }
                ?: throw IllegalArgumentException("$KEY is a whole number of minutes, 0 for no limit — not \"${value.trim().take(SHOWN)}\"")
        return minutes.toString()
    }

    companion object {
        private const val KEY = DeliverySettingKeys.SESSION_MAX_MINUTES

        /** Four hours: what a session may run while the setting is unset. */
        const val DEFAULT_MINUTES = 240L

        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        /** The limit in force now, each of its minutes [minute] long (a test shortens it); null when there is none (0). */
        fun of(
            settings: DeliverySettingsResolver,
            minute: Duration = Duration.ofMinutes(1),
        ): Duration? {
            val minutes = minutes(settings)
            return if (minutes == 0L) null else minute.multipliedBy(minutes)
        }

        /** The limit in force now, in minutes: 0 for none. What a run's record says its session was given. */
        fun minutes(settings: DeliverySettingsResolver): Long = settings.getLong(KEY, DEFAULT_MINUTES).takeIf { it >= 0 } ?: DEFAULT_MINUTES
    }
}
