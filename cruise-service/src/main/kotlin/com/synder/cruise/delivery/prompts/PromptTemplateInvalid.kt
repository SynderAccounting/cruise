package com.synder.cruise.delivery.prompts

/** Why a template was refused ([PromptTemplateRenderer.problems]); answered 400 `PROMPT_INVALID`. */
class PromptTemplateInvalid(
    val problems: List<String>,
) : RuntimeException("The prompt cannot be saved: ${problems.joinToString(" ")}") {
    companion object {
        const val CODE = "PROMPT_INVALID"
    }
}
