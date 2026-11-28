package com.synder.cruise.delivery.prompts

import com.fasterxml.jackson.annotation.JsonInclude

/**
 * Which template of a key a session's prompt was rendered with — what the run keeps beside the prompt itself. [version] is
 * the version its level saved: a project's or the organization's, or — a [PromptSource.TASK] one — the version of the task's
 * own text; none for a built-in one.
 */
data class TemplateUse(
    val source: PromptSource,
    val version: Int?,
    /**
     * Which of the code's texts a built-in template was ([PromptTemplateCatalog.builtinHash]), a built-in one having no
     * version; null for any other, and for a built-in one recorded before hashes were kept, whose text nobody can tell now.
     */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val hash: String? = null,
) {
    companion object {
        /** [template]'s use: where it came from, its version, and — a built-in one — the hash of its text. */
        fun of(template: PromptTemplate): TemplateUse =
            TemplateUse(
                template.source,
                template.version,
                hash = if (template.source == PromptSource.BUILTIN) PromptTemplateCatalog.builtinHash(template.key) else null,
            )
    }
}
