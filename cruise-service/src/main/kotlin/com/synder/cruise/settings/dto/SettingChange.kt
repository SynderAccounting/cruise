package com.synder.cruise.settings.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * One change of a settings page's Save changes (`PUT /api/settings/entries`): [value] for the key, or [reset] — Reset to
 * organization on a project's page, the organization's default removed on its own. Exactly one of the two.
 */
data class SettingChange(
    @field:NotBlank
    @field:Size(max = 200)
    val key: String,
    @field:Size(max = MAX_VALUE)
    val value: String? = null,
    val reset: Boolean = false,
)
