package com.synder.cruise.delivery.prompts

/**
 * One `{{NAME}}` a template may hold. A REQUIRED one is load-bearing — what the portal reads back, or what keeps the
 * session's git, documents and pull requests right — and must appear exactly once; an OPTIONAL one is data, used any
 * number of times or not at all.
 */
data class PromptPlaceholder(
    val name: String,
    val required: Boolean,
    val description: String,
    val mode: PlaceholderMode = PlaceholderMode.RAW,
) {
    val token: String get() = "{{$name}}"
}
