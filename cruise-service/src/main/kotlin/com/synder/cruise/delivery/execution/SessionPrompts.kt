package com.synder.cruise.delivery.execution

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.execution.domain.SessionPrompt
import com.synder.cruise.delivery.execution.repository.SessionPromptRepository
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.TemplateUse
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Keeps each local session's prompt beside its run record ([LocalPhaseExecutor]), and reads the template sources back. A
 * failure to keep it is logged and the session starts all the same: the prompt is a record of the run, not a condition of it.
 */
@Component
class SessionPrompts(
    private val prompts: SessionPromptRepository,
    private val mapper: ObjectMapper,
) {
    fun record(
        execution: PhaseExecution,
        spec: ExecutionSpec,
    ) {
        try {
            prompts.save(
                SessionPrompt(
                    executionId = execution.id!!,
                    prompt = spec.prompt,
                    templates = mapper.writeValueAsString(toJson(spec.promptTemplates)),
                ),
            )
        } catch (e: Exception) {
            logger.warn { "session-prompt: the prompt of ${execution.issueKey}'s ${execution.phaseKey} run was not kept: ${e.message}" }
        }
    }

    /** The `templates` column read back: `{KEY: {source, version, hash}}`; what cannot be read is left out. */
    fun templatesOf(json: String): Map<String, TemplateUse> =
        try {
            val tree = mapper.readTree(json)
            tree
                .properties()
                .mapNotNull { (key, use) ->
                    PromptSource.entries
                        .firstOrNull { it.name == use.path("source").asText() }
                        ?.let { source ->
                            key to
                                TemplateUse(
                                    source,
                                    use.path("version").takeIf { it.isInt }?.asInt(),
                                    use.path("hash").takeIf { it.isTextual }?.asText(),
                                )
                        }
                }.toMap()
        } catch (e: Exception) {
            logger.warn { "session-prompt: unreadable templates $json: ${e.message}" }
            emptyMap()
        }

    /** `{KEY: {source, version}}`, and a built-in template's `hash`: the code's text the run had, which no version names. */
    private fun toJson(uses: Map<String, TemplateUse>): Map<String, Map<String, Any?>> =
        uses.mapValues { (key, use) ->
            val hash = use.hash ?: builtinHashOf(key, use)
            mapOf("source" to use.source.name, "version" to use.version) + (hash?.let { mapOf("hash" to it) } ?: emptyMap())
        }

    /** The hash of [key]'s built-in text when [use] is a built-in template of a key the code knows; null otherwise. */
    private fun builtinHashOf(
        key: String,
        use: TemplateUse,
    ): String? =
        if (use.source == PromptSource.BUILTIN) {
            PromptKey.entries.firstOrNull { it.name == key }?.let(PromptTemplateCatalog::builtinHash)
        } else {
            null
        }
}
