package com.synder.cruise.delivery.slack

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.stereotype.Component

/**
 * `slack.project` is empty — the organization's oldest live project — or the key of one of the organization's live
 * projects, stored as the project spells it. The organization is the one open: an organization's setting is written only
 * from inside it. Anything else is refused with the keys it could be, rather than stored and quietly read as the first
 * project.
 */
@Component
class SlackProjectValidator(
    private val tenants: TenantSource,
    private val projects: ProjectRepository,
) : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.SLACK_PROJECT) return value
        val wanted = value.trim()
        if (wanted.isEmpty()) return ""
        val orgId =
            requireNotNull(tenants.current()?.takeUnless { it.isPlatform }?.orgId) { "Open an organization to choose its Slack project" }
        val live = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId)
        val project =
            live.firstOrNull { it.key.equals(wanted, ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "$key is the key of one of the organization's live projects (${live.joinToString { it.key }}), or empty for its first",
                )
        return project.key
    }
}
