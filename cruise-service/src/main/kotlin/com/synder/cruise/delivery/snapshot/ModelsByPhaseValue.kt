package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import org.springframework.stereotype.Component

/**
 * A value of `delivery.models-by-phase` a task is given for itself (`PUT /api/delivery/{taskId}/settings`), checked before the
 * task keeps it: a JSON object whose keys are the ones the engine choice reads
 * ([com.synder.cruise.delivery.engine.EngineSelector]) — the agent phases, `BugFix` and `Default` — each an object with an
 * optional string `provider` and `model`, a provider that is named being an engine this server has ([AgentEngineRegistry]).
 * The engine choice falls back to Claude on anything else; a task's own value is refused instead, so its owner sees why.
 */
@Component
class ModelsByPhaseValue(
    private val engines: AgentEngineRegistry,
    private val mapper: ObjectMapper,
) {
    /** [raw] as the task keeps it — compact JSON, in its own order — or refused (400) with every reason it cannot be kept. */
    fun check(raw: String): String {
        val tree =
            try {
                mapper.readTree(raw)
            } catch (e: JacksonException) {
                throw IllegalArgumentException("modelsByPhase is not JSON: ${e.originalMessage}", e)
            }
        require(tree != null && tree.isObject) { "modelsByPhase is not a JSON object of phases, each {\"provider\", \"model\"}." }
        val problems = tree.properties().flatMap { (phase, entry) -> problemsOf(phase, entry) }
        require(problems.isEmpty()) { problems.joinToString(" ") }
        return mapper.writeValueAsString(tree)
    }

    /** What is wrong with [phase]'s [entry]; nothing for one the engine choice reads as it is written. */
    private fun problemsOf(
        phase: String,
        entry: JsonNode,
    ): List<String> {
        if (phase !in PHASES) return listOf("\"$phase\" is not a phase of modelsByPhase — expected one of ${PHASES.joinToString(", ")}.")
        if (!entry.isObject) return listOf("$phase is not an object of \"provider\" and \"model\".")
        val problems =
            entry.properties().mapNotNull { (field, value) ->
                when {
                    field !in FIELDS -> "$phase names \"$field\" — only \"provider\" and \"model\" are read."
                    !value.isTextual && !value.isNull -> "$phase's $field is not a string."
                    else -> null
                }
            }
        val provider = entry.path(PROVIDER).takeIf { it.isTextual }?.asText()
        if (!provider.isNullOrBlank() && engines.byId(provider) == null) {
            val known =
                engines
                    .all()
                    .map { it.id }
                    .sorted()
                    .joinToString(", ")
            return problems + "$phase runs on \"$provider\", an engine this server does not have — expected one of $known."
        }
        return problems
    }

    private companion object {
        /** The keys the engine choice reads: the agent phases, a QA bug fix's sessions, and the default for the rest. */
        val PHASES = listOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "BugFix", "Default")

        const val PROVIDER = "provider"

        /** What a phase's entry holds. */
        val FIELDS = setOf(PROVIDER, "model")
    }
}
