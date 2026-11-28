package com.synder.cruise.settings.service

import com.synder.cruise.settings.domain.SettingsEntry

/**
 * A check a setting passes before [SettingsService] deletes it: throws to refuse, saying why. A guard says nothing about
 * a key it does not own. It is handed the row itself, not just its key: one key may have a row on each level, and only
 * some of them may be what the portal cannot do without.
 */
fun interface SettingDeleteGuard {
    fun checkDeletable(entry: SettingsEntry)
}
