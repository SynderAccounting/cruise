package com.synder.cruise.settings.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.settings.dto.SettingChange
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The platform admin panel's writes of the server's settings, one audited action each in the platform's own log —
 * module `platform`, no organization: the request runs as nobody. The row names the key, never the value. Its own bean, so
 * the audit wraps the committed write ([SettingsService.putPlatform], [SettingsService.savePlatform],
 * [SettingsService.updatePlatformRow]), as
 * [SettingWrites] does for an organization's.
 */
@Component
class PlatformSettingWrites(
    private val settingsService: SettingsService,
) {
    @Audited(action = "set-platform-setting", module = "platform")
    fun set(
        key: String,
        request: SettingEntryRequest,
    ): SettingsResponse = settingsService.putPlatform(key, request).also { AuditNote.set("Set ${it.key} on the platform level") }

    /** The panel's Save changes: every change or none ([SettingsService.savePlatform]), one row in the log naming the keys. */
    @Audited(action = "save-platform-settings", module = "platform")
    fun saveAll(changes: List<SettingChange>) {
        AuditNote.set("Saved ${changes.size} settings on the platform level: ${changes.joinToString { it.key }}")
        settingsService.savePlatform(changes)
    }

    @Audited(action = "update-platform-setting", module = "platform")
    fun update(
        id: UUID,
        request: UpdateSettingsRequest,
    ): SettingsResponse = settingsService.updatePlatformRow(id, request).also { AuditNote.set("Changed ${it.key}, a platform row") }
}
