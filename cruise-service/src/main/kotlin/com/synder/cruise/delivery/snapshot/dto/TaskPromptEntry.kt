package com.synder.cruise.delivery.snapshot.dto

import com.synder.cruise.delivery.prompts.TemplateUse

/**
 * A prompt key's template: the one the next session is rendered with, the one the snapshot recorded, and the one a task
 * starting now would get ([backend]). [kept]: the task has a snapshot and keeps its templates; [setForTask]: the template it
 * keeps is a text of the task's own (`source: TASK`) — not a difference from the project, a change made for the task.
 */
data class TaskPromptEntry(
    val key: String,
    val next: TemplateUse,
    val snapshot: TemplateUse?,
    val backend: TemplateUse,
    val kept: Boolean,
    val setForTask: Boolean,
)
