package com.synder.cruise.integration.github

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.annotation.PostConstruct
import org.springframework.stereotype.Component

/**
 * Where the portal's own GitHub token in force is saved, for the sentences of [GitHubAuthTrouble]: "The portal's GitHub token
 * saved in project Web's settings could not …  Fix it in project Web's settings → GitHub". A project's token overrides its
 * organization's, and its organization's the platform's, so "Organization settings, or the project's" sent people to the one
 * they had just fixed while the other stayed dead.
 *
 * Read for the current tenant, as the token itself is; a call with no tenant names no place.
 */
@Component
class PortalTokenPlaces(
    private val lookup: SettingsLookup,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
) {
    @PostConstruct
    fun register() {
        GitHubAuthTrouble.portalTokenPlace = ::current
    }

    /** The place of the GitHub token the current tenant's work runs under; null with no tenant, or no token saved anywhere. */
    fun current(): GitHubAuthTrouble.PortalTokenPlace? {
        val tenant = lookup.tenant() ?: return null
        val entry = lookup.effective(IntegrationKeys.GITHUB_TOKEN) ?: return null
        val organization = organizations.findById(tenant.orgId).map { it.name }.orElse("the organization")
        return when (entry.level) {
            SettingLevel.PROJECT -> {
                val project = entry.projectId?.let { id -> projects.findById(id).map { it.name }.orElse(null) } ?: "this"
                GitHubAuthTrouble.PortalTokenPlace(
                    source = "saved in project $project's settings",
                    fix = "in project $project's settings → GitHub, where it overrides $organization's Organization settings",
                )
            }
            SettingLevel.ORG ->
                GitHubAuthTrouble.PortalTokenPlace(
                    source = "saved in $organization's Organization settings",
                    fix =
                        "in $organization's Organization settings → GitHub " +
                            "(a project with a token of its own in its settings uses that one instead)",
                )
            SettingLevel.PLATFORM ->
                GitHubAuthTrouble.PortalTokenPlace(
                    source = "set for the whole platform",
                    fix = "in Platform admin → Platform settings, or give $organization a token of its own in Organization settings → GitHub",
                )
        }
    }
}
