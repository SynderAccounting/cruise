package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingLevel
import jakarta.validation.Valid
import jakarta.validation.constraints.Size

/** A settings page's Save changes: every change on [level], saved together or not at all. */
data class SettingBatchRequest(
    val level: SettingLevel,
    @field:Size(min = 1, max = 200)
    @field:Valid
    val changes: List<SettingChange>,
)
