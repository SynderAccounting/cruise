package com.synder.cruise.delivery.prompts.dto

import java.util.UUID

data class PromptPreviewRequest(
    val taskId: UUID? = null,
    /** An unsaved draft of the key's text; none — the text the project's sessions read now. */
    val body: String? = null,
)
