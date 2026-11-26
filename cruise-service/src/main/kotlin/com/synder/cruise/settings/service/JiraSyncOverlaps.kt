package com.synder.cruise.settings.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.JiraSyncOverlap
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.stereotype.Component

/**
 * The organization's other live projects whose Jira sync takes the issues the open project's sync takes, for
 * the warning on the project's Jira settings: two projects synced from one Jira project would each make a task of every
 * issue. Projects may have Jira hosts of their own, so a match is the same host and the same Jira project, with sync labels
 * that meet — the same label, or none on either side, since a sync with no label takes every ready issue.
 *
 * Each project's values are the ones its sync reads: its own row, else its organization's ([SettingsLookup.pick]), else the
 * default in code. A project whose sync is off takes nothing and is left out; the open project's own switch is not looked
 * at — the warning is worth most before the switch is turned on.
 */
@Component
class JiraSyncOverlaps(
    private val repository: SettingsRepository,
    private val projects: ProjectRepository,
    private val settingsService: SettingsService,
) {
    /** The projects of [tenant]'s organization, other than its own, whose sync meets its; empty when its sync names no Jira project. */
    fun of(tenant: Tenant): List<JiraSyncOverlap> {
        val rows = KEYS.associateWith { repository.findAllByKey(it) }
        val own = syncOf(tenant, rows) ?: return emptyList()
        return projects
            .findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(tenant.orgId)
            .filter { it.id != tenant.projectId }
            .mapNotNull { other ->
                val theirs = syncOf(Tenant(other.orgId, other.id, other.storageKey), rows)
                if (theirs == null || !theirs.enabled || !own.meets(theirs)) return@mapNotNull null
                JiraSyncOverlap(other.key, other.name, theirs.projectKey, theirs.label.ifEmpty { null })
            }
    }

    /** What [tenant]'s sync reads; null when it has no Jira host or no Jira project to read from. */
    private fun syncOf(
        tenant: Tenant,
        rows: Map<String, List<SettingsEntry>>,
    ): Sync? {
        fun value(key: String): String? =
            SettingsLookup
                .pick(rows.getValue(key), tenant)
                ?.let(settingsService::decrypted)
                ?.trim()
                ?.ifEmpty { null }
        val host = value(IntegrationKeys.JIRA_URL)?.let(::hostOf) ?: return null
        val projectKey = value(DeliverySettingKeys.JIRA_PROJECT_KEY)?.uppercase() ?: return null
        // As DeliverySettingsResolver.getBoolean reads it, with the default the sync has (DeliveryJiraSyncService.scheduledSync).
        val enabled = value(DeliverySettingKeys.JIRA_SYNC_ENABLED)?.lowercase()?.let { it == "true" || it == "1" } ?: true
        return Sync(host, projectKey, value(DeliverySettingKeys.JIRA_SYNC_LABEL).orEmpty(), enabled)
    }

    private data class Sync(
        val host: String,
        val projectKey: String,
        val label: String,
        val enabled: Boolean,
    ) {
        fun meets(other: Sync): Boolean =
            host == other.host &&
                projectKey == other.projectKey &&
                (label.isEmpty() || other.label.isEmpty() || label.equals(other.label, ignoreCase = true))
    }

    private companion object {
        val KEYS =
            listOf(
                IntegrationKeys.JIRA_URL,
                DeliverySettingKeys.JIRA_PROJECT_KEY,
                DeliverySettingKeys.JIRA_SYNC_ENABLED,
                DeliverySettingKeys.JIRA_SYNC_LABEL,
            )

        /** `https://Acme.atlassian.net/` and `acme.atlassian.net` are one host. */
        fun hostOf(url: String): String? =
            url
                .lowercase()
                .substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .ifEmpty { null }
    }
}
