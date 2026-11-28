package com.synder.cruise.delivery.snapshot.dto

import com.synder.cruise.delivery.prompts.TemplateUse
import java.time.Instant
import java.util.UUID

/**
 * `GET /api/delivery/{taskId}/sessions`: one of the task's runs, local or external, of any kind. [settingsVersion] is null
 * and [drift] empty for a run opened before settings versions were kept; [templates] is empty for a run whose prompt was not kept.
 */
data class TaskSessionResponse(
    val executionId: UUID,
    val phase: String,
    val kind: String,
    val repo: String?,
    val state: String,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val runner: RunRunner,
    val agent: String?,
    val engine: String?,
    val model: String?,
    val reportedModel: String?,
    val authMethod: String?,
    val settingsVersion: Int?,
    val drift: List<String>,
    val promptKept: Boolean,
    val templates: Map<String, TemplateUse>,
)
