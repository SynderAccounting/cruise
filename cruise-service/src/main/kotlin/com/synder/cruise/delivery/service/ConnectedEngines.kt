package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.integration.CredentialResolver
import org.springframework.stereotype.Component

/**
 * Which engine runs a piece of the open project's work that belongs to no phase — the generation of a repository's
 * AGENTS.md. A phase names its engine (Model per phase); this work takes whichever the project has connected: an engine
 * its project may run on this server now, with the credential its sign-in method needs — Claude's subscription or API key,
 * unpaused; Codex's or Gemini's API key, or their subscription where the platform allows it.
 *
 * With several connected it is Default's (Model per phase → Default): the engine, and the model, the project runs unless
 * a phase says otherwise. When Default's is not connected, the first that is, in the engines' own order, on its own
 * default model. With none, the refusal is Default's own reason: what to set, and where.
 */
@Component
class ConnectedEngines(
    private val registry: AgentEngineRegistry,
    private val selector: EngineSelector,
    private val localSessions: LocalSessionPolicy,
    private val credentials: CredentialResolver,
) {
    /** The engine, model and sign-in method the open project's own work runs on now; throws [LocalSessionRefused] with the reason when it has none. */
    fun pick(): EngineChoice {
        val default = selector.resolveLive(DEFAULT_PHASE)
        val why = refusal(default) ?: return default
        return registry
            .all()
            .filter { it.id != default.engine.id }
            .map(selector::choiceOf)
            .firstOrNull { refusal(it) == null }
            ?: throw LocalSessionRefused(why)
    }

    /** Why the open project cannot run [choice] on this server now, in a sentence that says what to set; null when it can. */
    fun refusal(choice: EngineChoice): String? =
        localSessions.agentRefusal(claude = choice.engine.id == ClaudeEngine.ID)
            ?: localSessions.engineRefusal(choice)
            ?: missingKey(choice)

    /**
     * Whether the open project has an engine other than [engineId] connected: its work has something to run on without
     * that one — so a page has no reason to warn that [engineId] alone is missing.
     */
    fun anyBesides(engineId: String): Boolean = registry.all().any { it.id != engineId && refusal(selector.choiceOf(it)) == null }

    /** The engines other than [engineId] the open project has connected ([anyBesides]), in the engines' own order. */
    fun besides(engineId: String): List<AgentEngine> = registry.all().filter { it.id != engineId && refusal(selector.choiceOf(it)) == null }

    /** Every engine the portal knows other than [engineId], connected or not, in the engines' own order. */
    fun othersThan(engineId: String): List<AgentEngine> = registry.all().filter { it.id != engineId }

    /** Codex or Gemini by an API key nobody set. Claude's credential is the gate's to judge ([LocalSessionPolicy]). */
    private fun missingKey(choice: EngineChoice): String? {
        if (choice.authMethod != AuthMethod.API_KEY || choice.engine.id == ClaudeEngine.ID) return null
        val key = choice.engine.apiKeyEnvVar ?: return null
        if (credentials.resolveOrNull(key) != null) return null
        return "${choice.engine.displayName} is not connected: set ${choice.engine.apiKeyLabel} in $KEYS_PAGE"
    }

    private companion object {
        /** The row of Model per phase every phase follows unless it names its own. */
        const val DEFAULT_PHASE = "Default"

        /** Where an organization's manager sets Codex's and Gemini's API keys. */
        const val KEYS_PAGE = "Organization settings → Connections → AI Engine API"
    }
}
