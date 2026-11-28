package com.synder.cruise.delivery.prompts.dto

/** A preview: the [prompt] a task starting now would get, with the draft in place; what saving the draft would refuse ([problems]). */
data class PromptPreviewResponse(
    val prompt: String,
    val problems: List<String>,
)
