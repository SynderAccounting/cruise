package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.integration.CredentialResolver
import org.springframework.stereotype.Component

/**
 * The engines a chat can answer on, and whether the open project can run a turn on one now.
 *
 * Claude answers by its CLI's own list of read tools and a session it resumes. Codex and Gemini have neither: their CLI
 * is started anew for each message with the conversation in its prompt, and with every permission it has — so what holds
 * such a turn to reading is the session sandbox, which shows it the project read-only
 * ([com.synder.cruise.delivery.process.SandboxLayout.readOnlyProject]). Such a turn goes into the sandbox whether or not
 * `delivery.session-sandbox` is on — the switch says whether every session is confined, and this one must be. On a server
 * where the sandbox cannot run at all there is nothing to hold it, and such a chat is refused with that reason rather
 * than run on trust.
 */
@Component
class ChatEngines(
    private val registry: AgentEngineRegistry,
    private val selector: EngineSelector,
    private val connected: ConnectedEngines,
    private val runs: AgentRuns,
    private val credentials: CredentialResolver,
) {
    /** Every engine that can answer a chat, in the engines' own order. */
    fun all(): List<AgentEngine> = registry.all().filter { it.runsChats }

    /** The engine [chat] was started on; Claude for a chat that names none — every chat started before one could. */
    fun of(chat: Chat): AgentEngine = registry.byId(chat.engine)?.takeIf { it.runsChats } ?: claude()

    /** Whether [engine] answers its own way — Claude: read tools, a resumed session, an edit mode. */
    fun isClaude(engine: AgentEngine): Boolean = engine.id == ClaudeEngine.ID

    /**
     * Why the open project cannot run a chat's turn on [engine] now, in a sentence that says what to set; null when it can.
     * The project has to have the engine connected ([ConnectedEngines.refusal]) and, for an engine held to reading by the
     * sandbox, the server has to be able to run one.
     */
    fun refusal(engine: AgentEngine): String? = connected.refusal(selector.choiceOf(engine)) ?: sandboxRefusal(engine)

    /** Why [chat] cannot be switched to edit mode, or null when it can: writing is Claude's, by its Edit and Write tools. */
    fun editRefusal(chat: Chat): String? =
        of(chat).takeUnless(::isClaude)?.let { engine ->
            "Edit mode works in a chat on Claude only: this one answers on ${engine.displayName}, which reads the repositories and " +
                "cannot change them. Start a chat on Claude to edit."
        }

    /** [engine]'s sign-in as the open project has it set, put into a turn's [environment]. */
    fun signIn(
        engine: AgentEngine,
        environment: MutableMap<String, String>,
    ) = engine.injectAuthEnv(environment, credentials, selector.choiceOf(engine).authMethod)

    private fun sandboxRefusal(engine: AgentEngine): String? =
        if (isClaude(engine)) {
            null
        } else {
            runs.confinedRefusal()?.let { why ->
                "${engine.displayName} answers a chat only inside the session sandbox, which holds it to reading the repositories — and $why. " +
                    "Platform admin → Platform settings → Execution & paths → Session sandbox says what the server lacks."
            }
        }

    private fun claude(): AgentEngine = registry.byId(ClaudeEngine.ID) ?: error("Claude engine ('${ClaudeEngine.ID}') is not registered")
}
