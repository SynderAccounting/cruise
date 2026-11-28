package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * How many organizations one person may have created:
 * `platform.organizations-per-person`, a server setting seeded 3. The organizations they created count while
 * they are not archived — archiving one frees its place. A whole number from 1 to 100: anything else is refused when it is
 * saved ([validate]) — saved empty, it reads as [DEFAULT] — and read as [DEFAULT] when a row written some other way holds
 * it ([of]).
 */
@Component
class OrganizationsPerPerson : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val limit =
            value.trim().toIntOrNull()?.takeIf { it in RANGE }
                ?: throw IllegalArgumentException(
                    "$KEY is a whole number of organizations from ${RANGE.first} to ${RANGE.last}, not \"${value.trim().take(SHOWN)}\"",
                )
        return limit.toString()
    }

    companion object {
        private const val KEY = PlatformSettingKeys.ORGANIZATIONS_PER_PERSON

        /** What the seeded setting holds, and what an unset or unusable value reads as. */
        const val DEFAULT = 3

        /** The values a platform admin may save. */
        val RANGE = 1..100

        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        /** The limit in force now. */
        fun of(settings: DeliverySettingsResolver): Int = settings.getInt(KEY, DEFAULT).takeIf { it in RANGE } ?: DEFAULT

        /** Why a person who created [limit] organizations, none of them archived, may not create another. */
        fun refusal(limit: Int): String = "You can create up to $limit organization${if (limit == 1) "" else "s"}"
    }
}
