package com.synder.cruise.delivery.prompts

/** One key's template as resolved for a project: its text, and where it came from — the version that level saved, if any. */
data class PromptTemplate(
    val key: PromptKey,
    val body: String,
    val source: PromptSource,
    val version: Int?,
)
