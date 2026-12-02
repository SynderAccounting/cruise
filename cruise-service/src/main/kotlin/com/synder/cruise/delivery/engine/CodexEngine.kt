package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import java.io.File

/**
 * OpenAI Codex CLI. `codex exec --json` runs non-interactively and emits newline-delimited JSON events.
 * Subscription auth = an existing `~/.codex/auth.json` in the project's HOME, where the platform allows it; API-key auth =
 * the organization's OpenAI key, handed to the CLI as `CODEX_API_KEY` — the variable `codex exec` reads a key from.
 * `OPENAI_API_KEY` alone it does not send: a run with only that ended on OpenAI's "Missing bearer or basic
 * authentication in header" (seen with release 0.166, a made-up key: with `CODEX_API_KEY` the same run got as far as
 * "Incorrect API key provided").
 */
class CodexEngine(
    private val binary: () -> String,
) : AgentEngine {
    private val mapper = ObjectMapper()

    override val id = EngineId.CODEX.id
    override val displayName = "Codex"
    override val modelsSetting = DeliverySettingKeys.CODEX_MODELS
    override val supportedAuth = listOf(AuthMethod.API_KEY, AuthMethod.SUBSCRIPTION)

    /** Its API key, unless a project chooses the subscription — a login in the project's HOME, where the platform allows it. */
    override val defaultAuth = AuthMethod.API_KEY

    /** Its subscription is the CLI's login in the project's HOME: only where the platform allows it ([EngineSubscriptionPolicy]). */
    override val subscriptionIsServerLogin = true
    override val apiKeyLabel = "an OpenAI API key"
    override val apiKeyEnvVar = IntegrationKeys.OPENAI_API_KEY
    override val runsChats = true

    /** `~/.codex`: its sign-in, its settings, its logs. */
    override val homeState = listOf(".codex")

    /** `codex exec` has a sandbox of its own, which the portal's cannot hold: the portal's mount is what holds a run to reading. */
    override val readOnlyBySandbox = true

    override fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
    ): List<String> =
        buildList {
            add(binary())
            add("exec")
            if (!model.isNullOrBlank()) {
                add("--model")
                add(model)
            }
            add("--json")
            // No sandbox, so a directory to read besides the working one (a task's snapshot) needs no flag of its own.
            add("--dangerously-bypass-approvals-and-sandbox")
            add(prompt) // prompt is positional
        }

    /**
     * A chat's turn: a session's command — no sandbox of the CLI's own, the project is read-only by the portal's — that
     * keeps no session of its own (`--ephemeral`: the conversation comes with each message) and leaves its last message in
     * a file (`--output-last-message`), which is the answer whatever the events between were.
     */
    override fun chatTurn(
        prompt: String,
        model: String?,
        readDirs: List<String>,
        temp: File?,
    ): ChatTurn {
        val answer = temp?.let { File(it, CHAT_ANSWER) }
        val command =
            buildList {
                add(binary())
                add("exec")
                if (!model.isNullOrBlank()) {
                    add("--model")
                    add(model)
                }
                add("--json")
                add("--dangerously-bypass-approvals-and-sandbox")
                add("--ephemeral")
                answer?.let {
                    add("--output-last-message")
                    add(it.path)
                }
                add(prompt)
            }
        return ChatTurn(command, CodexChat(mapper), answer)
    }

    override fun injectAuthEnv(
        env: MutableMap<String, String>,
        creds: CredentialResolver,
        method: AuthMethod,
    ) {
        if (method == AuthMethod.API_KEY) {
            creds.resolveOrNull(IntegrationKeys.OPENAI_API_KEY)?.let {
                // What `codex exec` signs in with; the key's own name stays beside it for whatever the session runs.
                env[CLI_API_KEY] = it
                env[apiKeyEnvVar] = it
            }
        }
        // SUBSCRIPTION: rely on ~/.codex/auth.json present in the container — inject nothing.
    }

    /** The agent's message, whole: each one it finishes (`item.completed` of an `agent_message`) — the last is its answer. */
    override fun resultText(rawLine: String): String? {
        if (rawLine.isBlank()) return null
        val event =
            try {
                mapper.readTree(rawLine)
            } catch (_: Exception) {
                return null
            }
        if (event?.get("type")?.asText() != "item.completed") return null
        val item = event["item"]?.takeIf { it["type"]?.asText() == "agent_message" } ?: return null
        return item["text"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
    }

    override fun formatOutputLine(rawLine: String): String {
        val line = rawLine.trim()
        if (line.isEmpty()) return ""
        return try {
            val node = mapper.readTree(line)
            // Codex JSONL events: surface assistant text when present; otherwise pass the compact line.
            val text = node.get("message")?.get("content")?.asText() ?: node.get("text")?.asText()
            text ?: line
        } catch (_: Exception) {
            line // not JSON (progress line) — pass through
        }
    }

    companion object {
        /** The variable `codex exec` takes an API key from. */
        const val CLI_API_KEY = "CODEX_API_KEY"

        /** The file a chat's turn leaves its last message in, in the run's temporary directory. */
        private const val CHAT_ANSWER = "chat-answer.md"
    }
}
