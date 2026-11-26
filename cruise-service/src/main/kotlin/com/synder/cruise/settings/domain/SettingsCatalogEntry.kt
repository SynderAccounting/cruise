package com.synder.cruise.settings.domain

/**
 * One settings key as the pages show it. Its page is its level ([homeLevel], from [SettingScopes]); [category] and
 * [encrypted] are fixed here, whatever a caller says.
 */
data class SettingsCatalogEntry(
    val key: String,
    val category: SettingsCategory,
    val section: SettingSection,
    val editor: String,
    /** An organization's key a project may set for itself: its project row overrides the organization's. */
    val overridable: Boolean = false,
    val feature: SettingFeature? = null,
) {
    val homeLevel: SettingLevel get() = SettingScopes.levelOf(key, category)

    /** A secret's row is stored encrypted, and its value never leaves the server. */
    val encrypted: Boolean get() = editor == SettingEditor.SECRET
}
