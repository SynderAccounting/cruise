package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The value of [DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES]: how many minutes a pause of a Claude subscription whose
 * credit ran out lasts when the CLI gave no time its limit resets ([ClaudeCreditPauses]). A plan's session and weekly limits
 * reset by themselves, so a pause that only a manager could end would hold its projects' queues overnight. A whole number
 * from 0 — a pause lasts until a manager resumes it — to [MAX_MINUTES], a week; anything else is refused when it is saved
 * ([validate]), and read as [DEFAULT_MINUTES] when a row written some other way holds it ([minutesOf]). Saved empty, the
 * default.
 */
@Component
class ClaudePauseRetry : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val minutes =
            minutesOf(value)
                ?: throw IllegalArgumentException(
                    "$KEY is a whole number of minutes from 0 (a pause lasts until a manager resumes it) to $MAX_MINUTES (a week), " +
                        "not \"${value.trim().take(SHOWN)}\"",
                )
        return minutes.toString()
    }

    companion object {
        private const val KEY = DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES

        /** What is seeded, and what an unset or unreadable value reads as. */
        const val DEFAULT_MINUTES = 60

        /** A week. */
        const val MAX_MINUTES = 10_080

        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        /** [value]'s minutes when it is a whole number from 0 to [MAX_MINUTES]; null when it is anything else. */
        fun minutesOf(value: String): Int? = value.trim().toIntOrNull()?.takeIf { it in 0..MAX_MINUTES }
    }
}
