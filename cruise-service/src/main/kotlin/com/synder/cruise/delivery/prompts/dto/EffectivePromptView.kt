package com.synder.cruise.delivery.prompts.dto

import com.synder.cruise.delivery.prompts.PromptSource
import java.time.Instant

/** The text a level's sessions read, and where it comes from. Version, author and time are null for the built-in text. */
data class EffectivePromptView(
    val source: PromptSource,
    val version: Int?,
    val body: String,
    val updatedBy: String?,
    val updatedAt: Instant?,
)
