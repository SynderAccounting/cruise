package com.synder.cruise.delivery.prompts.dto

/** A text that cannot be saved, and every reason why. */
data class PromptInvalidResponse(
    val code: String,
    val message: String,
    val problems: List<String>,
)
