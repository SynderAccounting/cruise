package com.synder.cruise.settings.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.settings.domain.SettingFeature
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.dto.SettingChange
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingsResponse
import org.springframework.stereotype.Component

/**
 * The settings pages' writes, one audited action each — the audit row names the key and the level, never the value. Its
 * own bean, so the audit wraps the committed write ([SettingsService.put], [SettingsService.reset]); which one a request is
 * the pages' controller says. A QA setting is refused in an organization without QA, whose pages do not show it (409), and
 * so is a key of an integration the organization may not use (409 `INTEGRATION_NOT_AVAILABLE`, [IntegrationAvailability]).
 */
@Component
class SettingWrites(
    private val settingsService: SettingsService,
    private val qa: QaFeature,
    private val integrations: IntegrationAvailability,
) {
    @Audited(action = "set-setting", module = "settings")
    fun set(
        key: String,
        level: SettingLevel,
        request: SettingEntryRequest,
    ): SettingsResponse {
        AuditNote.set("Set $key on the ${level.name.lowercase()} level")
        requireFeature(key, level)
        return settingsService.put(key, level, request)
    }

    @Audited(action = "override-setting", module = "settings")
    fun override(
        key: String,
        request: SettingEntryRequest,
    ): SettingsResponse {
        AuditNote.set("Overrode $key for the project")
        requireFeature(key, SettingLevel.PROJECT)
        return settingsService.put(key, SettingLevel.PROJECT, request)
    }

    @Audited(action = "reset-setting", module = "settings")
    fun reset(key: String) {
        AuditNote.set("Reset $key to the organization's value")
        requireFeature(key, SettingLevel.PROJECT)
        settingsService.reset(key)
    }

    /**
     * A page's Save changes, as one audited action whose note lists the keys (never a value): every change saved together
     * or none ([SettingsService.saveAll]). The QA and integration checks run for every key before anything is written.
     */
    @Audited(action = "save-settings", module = "settings")
    fun saveAll(
        level: SettingLevel,
        changes: List<SettingChange>,
    ) {
        val keys = changes.joinToString { if (it.reset) "${it.key} (reset)" else it.key }
        AuditNote.set("Saved ${changes.size} settings on the ${level.name.lowercase()} level: $keys")
        if (level != SettingLevel.PLATFORM) changes.forEach { requireFeature(it.key, level) }
        settingsService.saveAll(level, changes)
    }

    /** Removes the organization's default of a project's [key]: its projects without their own read the default in the code. */
    @Audited(action = "remove-project-default", module = "settings")
    fun removeDefault(key: String) {
        AuditNote.set("Removed the organization's default of $key for its projects")
        requireFeature(key, SettingLevel.ORG)
        settingsService.removeDefault(key)
    }

    /**
     * A QA setting of an organization without QA, or a key of an integration it may not use — never the server's
     * own settings, which neither marks.
     */
    private fun requireFeature(
        key: String,
        level: SettingLevel,
    ) {
        // The refusal says which switch is off: the organization's, or the project's.
        if (level != SettingLevel.PLATFORM && SettingsCatalog.entry(key)?.feature == SettingFeature.QA) qa.require()
        if (level != SettingLevel.PLATFORM) integrations.requireKey(key)
    }
}
