package com.synder.cruise.tenancy

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository

/**
 * The seed organization's Claude subscription, for an integration test that starts a Claude run of the seed project or builds its environment:
 * the seed organization needs its row as every organization does, and the migrations write none. The row is written only when
 * the seed organization has none, and only that one is deleted after, so a row the database had stays as it was.
 */
object SeedOrgClaude {
    const val TOKEN = "sk-ant-oat01-seed-org-test-token"

    /** Writes the seed organization's token row when it has none; answers the row it wrote, for [unsubscribe], or null. */
    fun subscribe(rows: SettingsRepository): SettingsEntry? {
        val key = IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN
        if (rows.findAllByKey(key).any { it.orgId == SeedTenancy.ORG_ID && it.projectId == null }) return null
        return rows.save(SettingsEntry(key, TOKEN, SettingsCategory.INTEGRATION_TOKEN, orgId = SeedTenancy.ORG_ID))
    }

    /** Deletes [written], the row [subscribe] wrote; nothing when it wrote none. */
    fun unsubscribe(
        rows: SettingsRepository,
        written: SettingsEntry?,
    ) {
        written?.let(rows::delete)
    }

    /** [block] with the seed organization's token row there. */
    fun <T> subscribed(
        rows: SettingsRepository,
        block: () -> T,
    ): T {
        val written = subscribe(rows)
        try {
            return block()
        } finally {
            unsubscribe(rows, written)
        }
    }
}
