package com.synder.cruise.delivery.prompts.dto

import java.time.Instant

/** One saved version, newest first: a text, or a reset (no body). */
data class PromptTemplateVersionView(
    val version: Int,
    val body: String?,
    val createdBy: String?,
    val createdAt: Instant,
)
