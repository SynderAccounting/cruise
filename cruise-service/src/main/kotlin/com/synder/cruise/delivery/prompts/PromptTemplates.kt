package com.synder.cruise.delivery.prompts

import com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService

/**
 * A template for every [PromptKey], as resolved for one project ([PromptTemplateResolverService]) — or the fixed set [BUILT_IN],
 * the code's own.
 */
class PromptTemplates(
    templates: Collection<PromptTemplate>,
) {
    private val byKey: Map<PromptKey, PromptTemplate> = templates.associateBy { it.key }

    init {
        require(byKey.keys == PromptKey.entries.toSet()) { "A template for every prompt key: missing ${PromptKey.entries - byKey.keys}" }
    }

    operator fun get(key: PromptKey): PromptTemplate = byKey.getValue(key)

    fun body(key: PromptKey): String = get(key).body

    /** Which templates of [keys] a prompt rendered with these used: `{KEY: {source, version}}` for its run. */
    fun uses(keys: Collection<PromptKey>): Map<String, TemplateUse> =
        keys.associate {
            it.name to
                get(it).let { t -> TemplateUse(t.source, t.version) }
        }

    /** These templates with [key]'s text replaced by [body] — a draft being previewed, never saved. */
    fun withDraft(
        key: PromptKey,
        body: String,
        source: PromptSource,
    ): PromptTemplates = PromptTemplates(byKey.values.map { if (it.key == key) PromptTemplate(key, body, source, null) else it })

    companion object {
        /** The code's own template of every key: what a project of an organization that wrote none of its own reads. */
        val BUILT_IN: PromptTemplates =
            PromptTemplates(PromptKey.entries.map { PromptTemplate(it, PromptTemplateCatalog.builtin(it), PromptSource.BUILTIN, null) })
    }
}
