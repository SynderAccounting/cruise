package com.synder.cruise.delivery.prompts.dto

/**
 * A refusal the Prompts pages tell apart by [code]: 400 `PROMPT_INVALID` (with `problems`), 409 `PROMPT_CONFLICT` (someone
 * saved or reset the prompt since the editor opened it — no `problems`).
 */
data class PromptErrorResponse(
    val code: String,
    val message: String,
)
