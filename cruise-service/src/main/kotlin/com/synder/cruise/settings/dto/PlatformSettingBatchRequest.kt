package com.synder.cruise.settings.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.Size

/** The platform admin panel's Save changes: every change a new value — the server's settings have nothing to reset to. */
data class PlatformSettingBatchRequest(
    @field:Size(min = 1, max = 200)
    @field:Valid
    val changes: List<SettingChange>,
)
