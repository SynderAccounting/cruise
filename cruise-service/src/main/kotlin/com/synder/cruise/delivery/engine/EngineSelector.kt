package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Resolves the engine + model + auth method for a phase from `delivery.models-by-phase` and
 * `delivery.engine-auth`. Never throws on bad config: an unknown/blank provider degrades to Claude,
 * so a misconfiguration falls back to today's behavior instead of breaking the pipeline.
 *
 * A task's work names its task ([resolve]): a task keeps the Model per phase of its settings snapshot, so a
 * change to the project's reaches the tasks that start afterwards, not one under way; a task with no snapshot runs on the
 * project's, as before. [resolveLive] is the project's own, for work that belongs to no task. The sign-in method is always
 * the project's, read live.
 */
@Component
class EngineSelector(
    private val registry: AgentEngineRegistry,
    private val settings: DeliverySettingsResolver,
    /** What each task keeps of its settings; null only in tests that build this by hand — every task runs on its project's. */
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService? = null,
) {
    /**
     * The engine a session of task [taskId]'s [phaseKey] runs on: by the Model per phase the task keeps
     * ([TaskSettingsSnapshotsService.keptModelsByPhase]), or — a task with no snapshot — the project's now.
     * [phaseKey] ∈ {RESEARCH, DESIGN, PLAN, IMPLEMENT, REVIEW, BugFix, Default}.
     */
    fun resolve(
        taskId: UUID,
        phaseKey: String,
    ): EngineChoice = choose(modelsFor(taskId), phaseKey)

    /** The project's own engine for [phaseKey] now — for work no task is behind: the engines it has connected, say. */
    fun resolveLive(phaseKey: String): EngineChoice = choose(liveModels(), phaseKey)

    /** The Model per phase task [taskId]'s sessions run on: the one it keeps, else the project's. */
    private fun modelsFor(taskId: UUID): String = taskSettingsSnapshotsService?.keptModelsByPhase(taskId) ?: liveModels()

    private fun liveModels(): String = settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")

    /** [phaseKey]'s entry of [models] — a value of `delivery.models-by-phase` — else Default's, else Claude on its own default. */
    private fun choose(
        models: String,
        phaseKey: String,
    ): EngineChoice {
        val byPhase = parse(models)
        val entry = byPhase[phaseKey] ?: byPhase["Default"]
        val providerId = entry?.get("provider")?.takeIf { it.isNotBlank() }
        val engine =
            registry.byId(providerId) ?: run {
                if (providerId != null) {
                    logger.warn { "Unknown engine provider '$providerId' for $phaseKey — using Claude" }
                }
                claude()
            }
        val model = entry?.get("model")?.takeIf { it.isNotBlank() }
        return EngineChoice(engine, model, authFor(engine))
    }

    /** [engine] on its own default model, signed in the way the open project's `delivery.engine-auth` names for it. */
    fun choiceOf(engine: AgentEngine): EngineChoice = EngineChoice(engine, model = null, authMethod = authFor(engine))

    /**
     * The engine for a run of task [taskId] that must not write — a QA hand-over. The phase's own choice ([resolve]) when that
     * engine can be held to reading: by its CLI's list of read tools ([AgentEngine.supportsReadOnly]), or — [confinable]: the
     * session sandbox can run on this server — by the sandbox's read-only mount ([AgentEngine.readOnlyBySandbox]). Claude on
     * its default model when it cannot, since a writer must never be handed a read-only run.
     */
    fun resolveReadOnly(
        taskId: UUID,
        phaseKey: String,
        confinable: Boolean,
    ): EngineChoice = readOnly(resolve(taskId, phaseKey), phaseKey, confinable)

    /** [resolveReadOnly] on the project's own engine for [phaseKey] now ([resolveLive]) — for a launch no task's run pinned. */
    fun resolveReadOnlyLive(
        phaseKey: String,
        confinable: Boolean,
    ): EngineChoice = readOnly(resolveLive(phaseKey), phaseKey, confinable)

    /** [choice] when its engine can be held to reading ([resolveReadOnly]); Claude on its default model when it cannot. */
    private fun readOnly(
        choice: EngineChoice,
        phaseKey: String,
        confinable: Boolean,
    ): EngineChoice {
        if (choice.engine.supportsReadOnly || (confinable && choice.engine.readOnlyBySandbox)) return choice
        val claude = claude()
        logger.info { "${choice.engine.displayName} cannot be held to reading here — the read-only $phaseKey run goes to Claude" }
        return EngineChoice(claude, model = null, authMethod = authFor(claude))
    }

    /** Claude's engine: what a phase runs on when its own cannot be found or held to reading. */
    private fun claude(): AgentEngine = registry.byId(EngineId.CLAUDE.id) ?: error("Claude engine ('${EngineId.CLAUDE.id}') is not registered")

    /** [engine]'s method as the open project's `delivery.engine-auth` names it; the engine's own default when it names none. */
    private fun authFor(engine: AgentEngine): AuthMethod =
        methodIn(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}"), engine.id, engine.defaultAuth)

    companion object {
        private val mapper = ObjectMapper()

        /**
         * The method [raw] — a value of `delivery.engine-auth`, `{provider: {method}}` — names for the engine [engineId];
         * [default], the engine's own ([AgentEngine.defaultAuth]), when it names none or cannot be read. Never inferred from
         * what the engine supports: Claude supports an API key, and a project that never chose stays on its
         * subscription. The one reading of the setting — the sessions' engine choice here, every `claude` process's
         * credential ([ClaudeCredentials]).
         */
        fun methodIn(
            raw: String,
            engineId: String,
            default: AuthMethod,
        ): AuthMethod {
            val named =
                try {
                    if (raw.isBlank()) {
                        null
                    } else {
                        mapper
                            .readTree(raw)
                            ?.get(engineId)
                            ?.get("method")
                            ?.takeIf { it.isTextual }
                            ?.asText()
                    }
                } catch (e: Exception) {
                    logger.warn { "Bad JSON in ${DeliverySettingKeys.ENGINE_AUTH}, ignoring: ${e.message}" }
                    null
                }
            return AuthMethod.fromSetting(named, default)
        }

        /**
         * [raw], a value of `delivery.engine-auth`, with [method] named for the engine [engineId] — spelled as the settings
         * pages' editor spells it — and every other engine's entry, and anything else the engine's own entry holds, as it was.
         * A value that cannot be read starts from nothing.
         */
        fun withMethod(
            raw: String,
            engineId: String,
            method: AuthMethod,
        ): String {
            val root =
                runCatching { mapper.readTree(raw.ifBlank { "{}" }) }.getOrNull() as? ObjectNode
                    ?: mapper.createObjectNode()
            val engine = root.get(engineId) as? ObjectNode ?: mapper.createObjectNode().also { root.set<JsonNode>(engineId, it) }
            engine.put("method", if (method == AuthMethod.API_KEY) "apiKey" else "subscription")
            return mapper.writeValueAsString(root)
        }

        @Suppress("UNCHECKED_CAST")
        private fun parse(raw: String): Map<String, Map<String, String>> =
            try {
                mapper.readValue(raw, Map::class.java) as Map<String, Map<String, String>>
            } catch (e: Exception) {
                logger.warn { "Bad JSON in engine settings, ignoring: ${e.message}" }
                emptyMap()
            }
    }
}
