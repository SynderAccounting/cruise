package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.dto.ChatEngineModels
import com.synder.cruise.delivery.dto.ChatModelsResponse
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.EngineModels
import org.springframework.stereotype.Component

/**
 * What a new chat can be started on: every engine that can answer a chat and that the open project can run a turn on now
 * ([ChatEngines.refusal] — connected, and for Codex and Gemini the session sandbox on), with the model names the platform
 * offers for it ([EngineModels]). An engine the project has not connected is not offered, nor are its models — so a
 * project with Gemini and Codex alone sees no Claude model.
 */
@Component
class ChatModels(
    private val registry: AgentEngineRegistry,
    private val engines: ChatEngines,
    private val models: EngineModels,
) {
    /** The engines a chat can start on now, each with its offered models — or why none can. */
    fun offered(): ChatModelsResponse {
        val able = engines.all()
        val refusals = able.associateWith(engines::refusal)
        val offered = able.filter { refusals[it] == null }.map { ChatEngineModels(it.id, it.displayName, models.of(it)) }
        if (offered.isNotEmpty()) return ChatModelsResponse(offered)
        // None can: one reason when it is everybody's — the project runs nothing here — else each engine's own, so that
        // whichever the project means to use says what it lacks.
        val reasons = able.mapNotNull { engine -> refusals[engine]?.let { engine.displayName to it } }
        val why =
            when {
                reasons.isEmpty() -> ""
                reasons.map { it.second }.distinct().size == 1 -> " " + reasons.first().second
                else -> " " + reasons.joinToString(" · ") { (name, reason) -> "$name: $reason" }
            }
        return ChatModelsResponse(emptyList(), refusal = "No engine of this project can answer a chat now.$why")
    }

    /**
     * What a new chat is started on, from what its request named. An [engine] has to be one a chat can start on now, and a
     * [model] one of the names offered for it; a model named alone is the first engine's. Nothing named: nothing kept, and
     * the chat runs as chats did before — Claude, on the model its CLI takes by itself. Throws [IllegalArgumentException]
     * with what can be picked.
     */
    fun chosen(
        engine: String?,
        model: String?,
    ): ChatModel {
        val wantedEngine = engine?.trim()?.takeIf { it.isNotEmpty() }
        val wantedModel = model?.trim()?.takeIf { it.isNotEmpty() }
        if (wantedEngine == null && wantedModel == null) return ChatModel(null, null)
        val offer = offered()
        require(offer.engines.isNotEmpty()) { offer.refusal ?: "No engine can run a chat" }
        val picked =
            if (wantedEngine == null) {
                offer.engines.first()
            } else {
                offer.engines.firstOrNull { it.id == wantedEngine }
                    ?: throw IllegalArgumentException(
                        "A chat cannot start on \"${wantedEngine.take(SHOWN)}\": pick one of ${offer.engines.joinToString(", ") { it.displayName }}",
                    )
            }
        require(wantedModel == null || wantedModel in picked.models) {
            "\"${wantedModel?.take(SHOWN)}\" is not a model offered for ${picked.displayName}: " +
                (if (picked.models.isEmpty()) "none is" else picked.models.joinToString(", ")) +
                ". A platform administrator sets the names in Platform settings → Execution & paths → Models offered"
        }
        return ChatModel(picked.id, wantedModel)
    }

    /** How the page names the engine a chat was started on; null for a chat that named none, or an engine no longer here. */
    fun nameOf(engine: String?): String? = registry.byId(engine)?.displayName

    private companion object {
        /** How much of a refused name its refusal repeats. */
        const val SHOWN = 60
    }
}
