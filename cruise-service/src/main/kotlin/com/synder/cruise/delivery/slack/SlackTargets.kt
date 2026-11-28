package com.synder.cruise.delivery.slack

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The organization a Slack request URL names (`/api/slack/{orgSlug}/…`) and its Slack project — found before anything of
 * the request is read, so nothing is looked up across organizations. The project is the one `slack.project` names (read as
 * the organization) while it is live, else the organization's oldest live project.
 */
@Component
class SlackTargets(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val settings: DeliverySettingsResolver,
    private val tenancy: Tenancy,
) {
    /**
     * The target of [orgSlug]; null for an unknown organization, one that is not ACTIVE, or one with no live project. Which
     * of them it was is logged here and never answered: the request is refused as a bad signature is, so a stranger learns
     * nothing of which organizations exist, while a manager's mistyped URL can still be found in the log.
     */
    fun resolve(orgSlug: String): SlackTarget? {
        val organization = organizations.findBySlug(orgSlug) ?: return noTarget(orgSlug, "no organization has this slug")
        if (organization.status != OrganizationStatus.ACTIVE) {
            return noTarget(orgSlug, "${organization.name} is ${organization.status.name.lowercase()}")
        }
        val orgId = requireNotNull(organization.id)
        val live = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId)
        if (live.isEmpty()) return noTarget(orgSlug, "${organization.name} has no live project")
        val configured = TenantContext.run(Tenant(orgId, null)) { settings.getString(DeliverySettingKeys.SLACK_PROJECT, "") }.trim()
        val project = live.firstOrNull { configured.isNotEmpty() && it.key.equals(configured, ignoreCase = true) } ?: live.first()
        val tenant =
            tenancy.tenantOf(requireNotNull(project.id)) ?: return noTarget(orgSlug, "${organization.name}'s project ${project.key} is not live")
        return SlackTarget(organization.name, requireNotNull(project.id), project.name, tenant)
    }

    /** Logs why [orgSlug]'s request has no target, the slug as the URL spelled it (unknown characters shown as `?`). */
    private fun noTarget(
        orgSlug: String,
        why: String,
    ): SlackTarget? {
        logger.info { "Slack: a request for organization '${orgSlug.take(SLUG_SHOWN).replace(UNSHOWN, "?")}' refused (401): $why" }
        return null
    }

    companion object {
        /** `organizations.slug` is varchar(63); a request URL may say anything, and the log shows that much of it. */
        private const val SLUG_SHOWN = 63

        private val UNSHOWN = Regex("[^A-Za-z0-9-]")
    }
}
