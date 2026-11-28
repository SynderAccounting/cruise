package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingFeature
import com.synder.cruise.settings.domain.SettingLevel
import java.time.Instant
import java.util.UUID

/**
 * A key on a page: how the page edits it ([section], [editor]), the level it lives on ([homeLevel]), whether a project may
 * override it, and the row that gives its value now ([source], [rowId]). A secret's [value] is masked; [hasValue] says
 * whether one is set. Under a project's own row of an organization's key — or of a project's key its organization holds a
 * default of — [inherited] is the organization's; on the organization's page, [overriddenIn] names the projects that set
 * their own.
 */
data class SettingsViewEntry(
    val key: String,
    val section: String,
    val editor: String,
    val homeLevel: SettingLevel,
    val overridable: Boolean,
    val encrypted: Boolean,
    val feature: SettingFeature?,
    val source: SettingSource,
    val rowId: UUID?,
    val value: String?,
    val hasValue: Boolean,
    val description: String?,
    val updatedAt: Instant?,
    val inherited: SettingsViewInherited?,
    val overriddenIn: List<SettingsViewProject>,
)
