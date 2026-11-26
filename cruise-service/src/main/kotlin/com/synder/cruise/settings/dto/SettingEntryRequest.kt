package com.synder.cruise.settings.dto

import jakarta.validation.constraints.Size

/**
 * A value set through the settings pages (`PUT /api/settings/entries/{key}`): the key and its level are the address's, a
 * new row's category and encryption the catalog's — anything else a caller sends is not read.
 */
data class SettingEntryRequest(
    /** May be empty where the key's own checks allow it. */
    @field:Size(max = MAX_VALUE)
    val value: String,
    @field:Size(max = 500)
    val description: String? = null,
)
