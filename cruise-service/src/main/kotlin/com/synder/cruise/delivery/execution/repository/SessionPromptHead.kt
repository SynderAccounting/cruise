package com.synder.cruise.delivery.execution.repository

import java.util.UUID

/** A run's stored prompt without its text: what the task's list of prompts shows. */
interface SessionPromptHead {
    val executionId: UUID
    val templates: String
}
