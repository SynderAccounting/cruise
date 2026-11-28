package com.synder.cruise.delivery.prompts.dto

import java.time.Instant

/**
 * The level's own template — its current version, when it is a text and not a reset. [problems] are why a stored template
 * cannot be used any more (a later release made a placeholder REQUIRED that it lacks): its sessions read the level above
 * until it is saved again. Empty normally.
 */
data class OwnPromptView(
    val version: Int,
    val body: String,
    val updatedBy: String?,
    val updatedAt: Instant,
    val problems: List<String> = emptyList(),
)
