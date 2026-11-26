package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * How many projects an organization may have: `platform.max-projects-per-organization`,
 * a server setting seeded 5. Every organization's projects count, archived ones included — archiving frees
 * no place; deleting one is a platform admin's. A whole number from 1: anything else is refused when it is saved
 * ([validate]) — saved empty, it reads as [DEFAULT] — and read as [DEFAULT] when a row written some other way holds it ([of]).
 */
@Component
class ProjectCap : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY || value.isBlank()) return value
        val cap =
            value.trim().toIntOrNull()?.takeIf { it >= 1 }
                ?: throw IllegalArgumentException("$KEY is a whole number of projects from 1, not \"${value.trim().take(SHOWN)}\"")
        return cap.toString()
    }

    companion object {
        private const val KEY = PlatformSettingKeys.MAX_PROJECTS_PER_ORGANIZATION

        /** What the seeded setting holds, and what an unset or unusable value reads as. */
        const val DEFAULT = 5

        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        /** The cap in force now. */
        fun of(settings: DeliverySettingsResolver): Int = settings.getInt(KEY, DEFAULT).takeIf { it >= 1 } ?: DEFAULT

        /** Why [organization], with [projects] projects, may not have another under [cap]. */
        fun refusal(
            organization: String,
            projects: Long,
            cap: Int,
        ): String =
            if (projects == cap.toLong()) {
                "$organization has $cap projects, the most an organization may have — ask the Cruise team for more."
            } else {
                "$organization has $projects projects, and $cap is the most an organization may have — ask the Cruise team for more."
            }
    }
}
