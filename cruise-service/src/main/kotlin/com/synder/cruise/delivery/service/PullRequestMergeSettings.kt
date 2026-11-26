package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The project's merge settings: whether its Lead merges from Cruise ([DeliverySettingKeys.PR_MERGE_ENABLED]), how
 * ([DeliverySettingKeys.PR_MERGE_METHOD], checked as it is saved) and whether the branch goes afterwards
 * ([DeliverySettingKeys.PR_MERGE_DELETE_BRANCH]).
 */
@Component
class PullRequestMergeSettings : SettingValidator {
    /** The merge method checked as it is saved: SQUASH, MERGE or REBASE in any case, stored in capitals; empty is the default. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.PR_MERGE_METHOD) return value
        val method = value.trim().uppercase()
        if (method.isEmpty()) return method
        require(method in MergeMethod.entries.map { it.name }) {
            "The merge method is SQUASH, MERGE or REBASE — not \"${value.trim().take(SHOWN)}\""
        }
        return method
    }

    companion object {
        /** How much of a refused value its refusal repeats. */
        private const val SHOWN = 40

        fun enabled(settings: DeliverySettingsResolver): Boolean = settings.getBoolean(DeliverySettingKeys.PR_MERGE_ENABLED, false)

        /** The project's merge method; unset or unreadable, squash. */
        fun method(settings: DeliverySettingsResolver): MergeMethod {
            // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
            val stored: String? = settings.getString(DeliverySettingKeys.PR_MERGE_METHOD, MergeMethod.SQUASH.name)
            val name = stored?.trim()?.uppercase()
            return MergeMethod.entries.firstOrNull { it.name == name } ?: MergeMethod.SQUASH
        }

        fun deletesBranch(settings: DeliverySettingsResolver): Boolean = settings.getBoolean(DeliverySettingKeys.PR_MERGE_DELETE_BRANCH, false)
    }
}
