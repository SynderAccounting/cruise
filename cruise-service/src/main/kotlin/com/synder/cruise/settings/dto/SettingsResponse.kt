package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCategory
import java.time.Instant

data class SettingsResponse(
    val id: String,
    val key: String,
    val value: String,
    val hasValue: Boolean,
    val category: SettingsCategory,
    val encrypted: Boolean,
    val description: String?,
    val createdAt: Instant?,
    val updatedAt: Instant?,
    /** Which level the row is on: the platform's, the organization's or the open project's. */
    val level: SettingLevel,
)
