package com.synder.cruise.settings.dto

import java.util.UUID

data class SettingsViewProject(
    val id: UUID,
    val key: String,
    val name: String,
)
