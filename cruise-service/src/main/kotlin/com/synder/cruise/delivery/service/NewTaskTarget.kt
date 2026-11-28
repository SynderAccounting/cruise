package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * Where a new task from Slack's `/cruise` or Chat's Create task goes: made in Cruise — the
 * default — or a Jira issue first, as before, when the project says `JIRA_AND_CRUISE` and has a Jira project to put it in.
 * The project's Jira sync and its New task form are not asked: those make what they always made.
 */
@Component
class NewTaskTarget(
    private val settings: DeliverySettingsResolver,
) : SettingValidator {
    /** Whether a new task of the current project is made from a Jira issue created for it. */
    fun inJira(): Boolean {
        val target = settings.getString(DeliverySettingKeys.NEW_TASK_TARGET, CRUISE).trim().uppercase()
        val jiraProject: String? = settings.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "")
        return target == JIRA_AND_CRUISE && !jiraProject.isNullOrBlank()
    }

    /** The setting checked as it is saved: `CRUISE` or `JIRA_AND_CRUISE`, in capitals. Every other key passes. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.NEW_TASK_TARGET) return value
        val target = value.trim().uppercase()
        if (target.isEmpty()) return target
        require(target in TARGETS) { "New tasks go to CRUISE or JIRA_AND_CRUISE" }
        return target
    }

    companion object {
        const val CRUISE = "CRUISE"
        const val JIRA_AND_CRUISE = "JIRA_AND_CRUISE"
        private val TARGETS = setOf(CRUISE, JIRA_AND_CRUISE)
    }
}
