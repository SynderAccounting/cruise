package com.synder.cruise.skills

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.UUID

/**
 * What an organization needs before skills are read or installed for it: its sessions run on this server, and a Claude
 * credential is set for it or one of its projects — a subscription token, and an API key for an organization whose Claude
 * signs in by one. The organization's deletion takes the rows.
 */
object ReadyClaude {
    const val TOKEN = "sk-ant-oat01-skills-test-token"

    /** Lets [organization] run sessions here and gives it Claude credentials of its own. */
    fun ready(
        organizations: OrganizationRepository,
        rows: SettingsRepository,
        organization: Organization,
    ) {
        organizations.save(organization.apply { localSessions = true })
        val orgId = requireNotNull(organization.id)
        subscribe(rows, orgId)
        rows.save(SettingsEntry(IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-skills-test-key", SettingsCategory.INTEGRATION_TOKEN, orgId = orgId))
    }

    /** A Claude subscription token for organization [orgId] — for its project [projectId] alone when given; the row written. */
    fun subscribe(
        rows: SettingsRepository,
        orgId: UUID,
        projectId: UUID? = null,
    ): SettingsEntry =
        rows.save(
            SettingsEntry(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, TOKEN, SettingsCategory.INTEGRATION_TOKEN, orgId = orgId, projectId = projectId),
        )
}
