package com.synder.cruise.delivery.prompts.dto

import com.synder.cruise.delivery.prompts.TemplateUse

/**
 * One prompt key of a task, as its own texts' editor shows it — `GET /api/delivery/{taskId}/prompt-templates`: the
 * template the task keeps — its next session is rendered with it — and its text ([next], [body]), and its project's now
 * ([backend], [backendBody]), the one a task starting now would get. A task with no snapshot keeps nothing yet: [next] is
 * [backend]. [setForTask]: what the task keeps is a text written for it alone (`source: TASK`).
 */
data class TaskPromptTemplateView(
    val key: String,
    val next: TemplateUse,
    val body: String,
    val backend: TemplateUse,
    val backendBody: String,
    val setForTask: Boolean,
)
