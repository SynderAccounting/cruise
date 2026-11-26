package com.synder.cruise.delivery.prompts.dto

import com.synder.cruise.delivery.prompts.TemplateUse
import java.time.Instant
import java.util.UUID

/** A run's stored prompt, whole: `GET /api/delivery/{taskId}/prompts/{executionId}`. */
data class SessionPromptDetail(
    val prompt: String,
    val executionId: UUID,
    val phase: String,
    val kind: String,
    val repo: String?,
    val startedAt: Instant?,
    val engine: String?,
    val templates: Map<String, TemplateUse>,
)
