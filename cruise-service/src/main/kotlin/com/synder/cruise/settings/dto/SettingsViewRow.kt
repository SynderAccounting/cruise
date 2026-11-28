package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingLevel
import java.time.Instant
import java.util.UUID

/** A row the catalog does not place on its level — an unknown key, or a key on another level than its own. */
data class SettingsViewRow(
    val rowId: UUID,
    val key: String,
    val level: SettingLevel,
    val value: String,
    val hasValue: Boolean,
    val encrypted: Boolean,
    val description: String?,
    val updatedAt: Instant?,
)
