package com.synder.cruise.delivery.prompts

/**
 * The level's own version is not the one the editor started from: somebody saved or reset the prompt since. Answered 409
 * `PROMPT_CONFLICT`, and nothing is written.
 */
class PromptTemplateConflict : RuntimeException(MESSAGE) {
    companion object {
        const val CODE = "PROMPT_CONFLICT"
        const val MESSAGE = "Someone saved this prompt since you opened it — reload to see their version."
    }
}
