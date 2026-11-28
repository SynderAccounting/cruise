package com.synder.cruise.delivery.prompts.dto

/**
 * `PUT /api/delivery/{taskId}/prompt-templates/{key}` — `{ body, baseVersion }`: the text of the task's own template of the
 * key, written over the task's settings version [baseVersion], the one the editor saw (required).
 */
data class TaskPromptTemplateEdit(
    val body: String? = null,
    val baseVersion: Int? = null,
)
