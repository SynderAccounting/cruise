package com.synder.cruise.settings.dto

import java.util.UUID

/** The organization's value of a key a project overrides: null [rowId] and [value] when the organization sets none. */
data class SettingsViewInherited(
    val rowId: UUID?,
    val value: String?,
    val hasValue: Boolean,
)
