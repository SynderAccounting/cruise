package com.synder.cruise.settings.dto

import jakarta.validation.constraints.Size

data class UpdateSettingsRequest(
    /** May be empty: a delivery setting saved empty is a choice its help explains. A token may not ([SettingsService]). */
    @field:Size(max = MAX_VALUE)
    val value: String,
    @field:Size(max = 500)
    val description: String? = null,
)
