package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import java.util.UUID

/**
 * Anthropic Claude CLI. It signs in with the project's subscription token (CLAUDE_CODE_OAUTH_TOKEN) or with
 * its Anthropic API key (ANTHROPIC_API_KEY) — one of them, never both, as `delivery.engine-auth` → `anthropic.method` says
 * ([ClaudeCredentials]), the subscription when it says nothing ([DEFAULT_AUTH]). [processEnvironment]
 * ([ClaudeProcessEnvironment.apply]) puts that one into the session's environment with the project's config directory: it
 * reads the method itself, for every launcher alike, so the method [injectAuthEnv] is handed is not needed. [creditWatch]
 * watches a session's output for that credential's credit, validity or rate limit ([ClaudeCreditWatch]).
 */
class ClaudeEngine(
    private val processEnvironment: (MutableMap<String, String>) -> Unit,
    private val creditWatch: (Map<String, String>, UUID?) -> RunWatch?,
    private val binary: () -> String,
) : AgentEngine {
    /** An engine that watches nothing — for the tests that only build commands or read output. */
    constructor(processEnvironment: (MutableMap<String, String>) -> Unit, binary: () -> String) :
        this(processEnvironment, { _, _ -> null }, binary)

    private val streamJsonMapper = ObjectMapper()

    override val id = ID
    override val displayName = "Claude"
    override val modelsSetting = DeliverySettingKeys.CLAUDE_MODELS
    override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION, AuthMethod.API_KEY)
    override val defaultAuth = DEFAULT_AUTH
    override val apiKeyEnvVar = IntegrationKeys.ANTHROPIC_API_KEY
    override val supportsReadOnly = true
    override val runsChats = true

    override fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
    ): List<String> = buildCommand(prompt, model, maxTurns, emptyList())

    /** [readDirs] are working directories of the session beside its own: its tools read them as they read the repository. */
    override fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
        readDirs: List<String>,
    ): List<String> =
        buildList {
            add(binary())
            add("--dangerously-skip-permissions")
            readDirs.forEach {
                add("--add-dir")
                add(it)
            }
            add("--max-turns")
            add(maxTurns.toString())
            if (!model.isNullOrBlank()) {
                add("--model")
                add(model)
            }
            add("--verbose")
            add("--output-format")
            add("stream-json")
            add("-p")
            add(prompt)
        }

    /**
     * The read tools, nothing else — no shell at all: without --dangerously-skip-permissions a tool outside the list needs
     * a permission nobody can give in print mode, so it is refused. [readDirs] are readable beside the working directory.
     */
    override fun buildReadOnlyCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
        readDirs: List<String>,
    ): List<String> =
        buildList {
            add(binary())
            add("--allowedTools")
            add(READ_ONLY_TOOLS)
            readDirs.forEach {
                add("--add-dir")
                add(it)
            }
            add("--max-turns")
            add(maxTurns.toString())
            if (!model.isNullOrBlank()) {
                add("--model")
                add(model)
            }
            add("--verbose")
            add("--output-format")
            add("stream-json")
            add("-p")
            add(prompt)
        }

    override fun resultText(rawLine: String): String? {
        if (rawLine.isBlank()) return null
        val node =
            try {
                streamJsonMapper.readTree(rawLine)
            } catch (_: Exception) {
                return null
            }
        if (node["type"]?.asText() != "result") return null
        return node["result"]?.takeIf { it.isTextual }?.asText()
    }

    /** The `system` event of subtype `init` that opens a stream-json run names its `model`. */
    override fun reportedModel(rawLine: String): String? {
        // Most lines are no init event: they are not parsed for one.
        if (!rawLine.contains("\"init\"")) return null
        val node =
            try {
                streamJsonMapper.readTree(rawLine)
            } catch (_: Exception) {
                return null
            }
        if (node["type"]?.asText() != "system" || node["subtype"]?.asText() != "init") return null
        return node["model"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
    }

    /**
     * The project's credential — its subscription's token or its API key, whichever its method names — and its config
     * directory ([ClaudeProcessEnvironment]).
     */
    override fun injectAuthEnv(
        env: MutableMap<String, String>,
        creds: CredentialResolver,
        method: AuthMethod,
    ) = processEnvironment(env)

    /** The session's credential, watched for its credit running out — and an API key for being refused or rate-limited ([ClaudeCreditWatch]). */
    override fun watch(
        environment: Map<String, String>,
        taskId: UUID?,
    ): RunWatch? = creditWatch(environment, taskId)

    override fun formatOutputLine(rawLine: String): String {
        if (rawLine.isBlank()) return ""
        val node: JsonNode =
            try {
                streamJsonMapper.readTree(rawLine)
            } catch (_: Exception) {
                return rawLine // not JSON → passthrough
            }

        return when (node["type"]?.asText()) {
            "system" -> {
                // Only surface session init once, omit the rest of system events.
                if (node["subtype"]?.asText() == "init") "[session started]" else ""
            }
            "assistant" -> {
                val content = node["message"]?.get("content") ?: return ""
                buildString {
                    content.forEach { item ->
                        when (item["type"]?.asText()) {
                            "text" -> {
                                val text = item["text"]?.asText()?.trim().orEmpty()
                                if (text.isNotEmpty()) append("[Claude] ").append(text).append('\n')
                            }
                            "tool_use" -> {
                                val name = item["name"]?.asText() ?: "?"
                                val input = item["input"]?.let { summarizeToolInput(name, it) } ?: ""
                                append("→ ").append(name).append(if (input.isNotEmpty()) "($input)" else "").append('\n')
                            }
                        }
                    }
                }.trimEnd()
            }
            "user" -> {
                // tool_result events — too noisy (full file contents, shell output). Skip.
                ""
            }
            "result" -> {
                val resultText = node["result"]?.asText()?.trim()
                val status = node["subtype"]?.asText() ?: "complete"
                buildString {
                    append("[Result: ").append(status).append("]")
                    if (!resultText.isNullOrEmpty()) append(' ').append(resultText.take(500))
                }
            }
            else -> ""
        }
    }

    /** Builds a short one-line summary of a tool input, keeping logs compact. */
    private fun summarizeToolInput(
        toolName: String,
        input: JsonNode,
    ): String {
        val keys = listOf("file_path", "path", "command", "pattern", "url", "query")
        for (k in keys) {
            val v = input[k]?.asText()
            if (!v.isNullOrBlank()) return v.take(200)
        }
        // Fallback: first string field we find, truncated.
        input.fields().forEach { (_, v) ->
            if (v.isTextual) return v.asText().take(200)
        }
        return ""
    }

    companion object {
        /** The engine's id in settings: `delivery.models-by-phase`, `delivery.engine-auth`. */
        val ID: String = EngineId.CLAUDE.id

        /**
         * How a project whose `delivery.engine-auth` names no method for Claude signs it in: by its subscription, as every
         * Claude run did before the API key — never by a key a project did not choose.
         */
        val DEFAULT_AUTH = AuthMethod.SUBSCRIPTION

        /** What a read-only run may use: reading and searching files. No shell — a rule for `git diff` would not cover `git -C x diff`. */
        const val READ_ONLY_TOOLS = "Read Grep Glob LS"

        private val reportMapper = ObjectMapper()

        /**
         * What the CLI itself says about the run in [rawLine] — an allowlist, read field by field, never the raw line: its
         * plain text (its messages on stderr, read with the output — a line that does not start with `{`); an `assistant`
         * event that carries an API `error` — that error and its text; a `result` marked `is_error` — its `result`, `errors`
         * and `api_error*` fields; an `api_retry` system event — its error fields. Anything else is null: the agent's text,
         * its tools' calls and output, the descriptions and summaries of its tasks, a hook's output, the commands a run was
         * refused (`permission_denials`), the answer of a run that succeeded — those say whatever a repository, a ticket or
         * a web page says, and none of it may pause a project. So is a JSON line cut short, a process killed while writing it.
         */
        fun cliReport(rawLine: String): CliReport? {
            val line = rawLine.trim()
            if (line.isEmpty()) return null
            if (!line.startsWith("{")) return CliReport(listOf(line), line, error = false)
            val node =
                try {
                    reportMapper.readTree(line)
                } catch (_: Exception) {
                    return null
                }
            if (node == null || !node.isObject) return null
            return when (node["type"]?.asText()) {
                "assistant" -> node["error"]?.takeUnless { it.isNull }?.let { assistantError(node, it) }
                "result" -> if (node["is_error"]?.asBoolean() == true) resultError(node) else null
                "system" -> if (node["subtype"]?.asText() == "api_retry") report(namedLike(node, "error"), null, retry = true) else null
                else -> null
            }
        }

        /** An `assistant` event with an API error: the error, and the message's text — the CLI's words for it. */
        private fun assistantError(
            node: JsonNode,
            error: JsonNode,
        ): CliReport? {
            val text = assistantText(node)
            return report(scalars(error) + listOfNotNull(text), text)
        }

        /** A failed `result`: its text, its errors and its API error's fields — not what the run was refused, nor its usage. */
        private fun resultError(node: JsonNode): CliReport? {
            val result = textOf(node["result"])
            val errors = scalars(node["errors"])
            return report(listOfNotNull(result) + errors + namedLike(node, "api_error"), result ?: errors.joinToString("; ").ifEmpty { null })
        }

        /** The values of [node]'s fields whose names start with [prefix]. */
        private fun namedLike(
            node: JsonNode,
            prefix: String,
        ): List<String> = node.properties().filter { it.key.startsWith(prefix) }.flatMap { scalars(it.value) }

        /**
         * [fields] as a report — [words], or the fields run together, for people — or null when there are none. [retry]: an
         * error the CLI is retrying, not one it gave up on.
         */
        private fun report(
            fields: List<String>,
            words: String?,
            retry: Boolean = false,
        ): CliReport? = fields.takeIf { it.isNotEmpty() }?.let { CliReport(it, words ?: it.joinToString(" "), error = true, retry = retry) }

        /** The plain values in [node] — a text, a number, the values of an array or an object — each as text. */
        private fun scalars(node: JsonNode?): List<String> =
            when {
                node == null || node.isNull || node.isMissingNode -> emptyList()
                node.isContainerNode -> node.flatMap { scalars(it) }
                else -> listOfNotNull(node.asText().trim().ifEmpty { null })
            }

        private fun assistantText(node: JsonNode): String? =
            node["message"]
                ?.get("content")
                ?.filter { it["type"]?.asText() == "text" }
                ?.mapNotNull { textOf(it["text"]) }
                ?.joinToString(" ")
                ?.ifBlank { null }

        private fun textOf(node: JsonNode?): String? =
            node
                ?.takeIf { it.isTextual }
                ?.asText()
                ?.trim()
                ?.ifEmpty { null }
    }
}
