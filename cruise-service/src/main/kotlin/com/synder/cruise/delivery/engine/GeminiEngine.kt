package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import java.io.File

/**
 * Google Gemini CLI. `gemini --skip-trust --yolo --output-format stream-json -p <prompt>` runs non-interactively and
 * emits newline-delimited JSON events. Subscription auth = the CLI's stored Google login in the
 * project's HOME, where the platform allows it; API-key auth = GEMINI_API_KEY.
 *
 * `--skip-trust`: since its release 0.39.1 the CLI trusts no folder by itself in a run without a terminal — it drops
 * `--yolo` and ends with exit code 55, "not running in a trusted directory". A session's folder is a repository the portal
 * cloned for its task, and the session is there to build and run what is in it: `--yolo` assumed that trust already.
 */
class GeminiEngine(
    /** What a quota's refusal reads like, as the platform has it now ([GeminiQuotaPatterns]); none unless given. */
    private val quota: () -> List<Regex> = { emptyList() },
    private val binary: () -> String,
) : AgentEngine {
    private val mapper = ObjectMapper()

    override val id = EngineId.GEMINI.id
    override val displayName = "Gemini"
    override val modelsSetting = DeliverySettingKeys.GEMINI_MODELS
    override val supportedAuth = listOf(AuthMethod.API_KEY, AuthMethod.SUBSCRIPTION)

    /** Its API key, unless a project chooses the subscription — a login in the project's HOME, where the platform allows it. */
    override val defaultAuth = AuthMethod.API_KEY

    /** Its subscription is the CLI's login in the project's HOME: only where the platform allows it ([EngineSubscriptionPolicy]). */
    override val subscriptionIsServerLogin = true
    override val apiKeyLabel = "a Gemini API key"
    override val apiKeyEnvVar = IntegrationKeys.GEMINI_API_KEY
    override val runsChats = true

    /** `~/.gemini`: its sign-in, its settings, what it keeps of a run. */
    override val homeState = listOf(".gemini")

    /** Its own mode for reading only is a request in a run with no terminal: the portal's mount is what holds a run to reading. */
    override val readOnlyBySandbox = true

    override fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
    ): List<String> = buildCommand(prompt, model, maxTurns, emptyList())

    /** [readDirs] join the session's workspace: Gemini's file tools read nothing outside it. */
    override fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
        readDirs: List<String>,
    ): List<String> =
        buildList {
            add(binary())
            if (!model.isNullOrBlank()) {
                add("--model")
                add(model)
            }
            if (readDirs.isNotEmpty()) {
                add("--include-directories")
                add(readDirs.joinToString(","))
            }
            add("--skip-trust")
            add("--yolo")
            add("--output-format")
            add("stream-json")
            add("-p")
            add(prompt)
        }

    override fun injectAuthEnv(
        env: MutableMap<String, String>,
        creds: CredentialResolver,
        method: AuthMethod,
    ) {
        if (method == AuthMethod.API_KEY) {
            creds.resolveOrNull(IntegrationKeys.GEMINI_API_KEY)?.let { env[apiKeyEnvVar] = it }
        }
        // SUBSCRIPTION: rely on the CLI's stored Google login in the container — inject nothing.
    }

    /**
     * A chat's turn: a session's own command, flag for flag — the one its phases run with — in a project the portal shows
     * it read-only. The CLI has a mode of its own for reading only, but in a run with no terminal it is a request, not a
     * limit: the mount is the limit.
     */
    override fun chatTurn(
        prompt: String,
        model: String?,
        readDirs: List<String>,
        temp: File?,
    ): ChatTurn = ChatTurn(buildCommand(prompt, model, 0, readDirs), GeminiChat(mapper, quota()))

    /** The `init` event that opens a stream-json run names its `model` — what the log's "[session started]" line says. */
    override fun reportedModel(rawLine: String): String? {
        val line = rawLine.trim()
        // Most lines are no init event: they are not parsed for one.
        if (!line.contains("\"init\"")) return null
        val event =
            try {
                mapper.readTree(line)?.takeIf { it.isObject }
            } catch (_: Exception) {
                null
            } ?: return null
        if (event["type"]?.asText() != "init") return null
        return event["model"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
    }

    /** One run's answer: the assistant's pieces since its last tool call, whole once the run ends well ([GeminiAnswer]). */
    override fun answerReader(): AnswerReader = GeminiAnswer(mapper)

    /** One run's events, read together: the agent's text arrives in pieces, and a quota is explained once ([GeminiLog]). */
    override fun outputFormat(): OutputFormat = GeminiLog(mapper, quota())

    /** One event by itself: a piece of the agent's text is a line of its own. */
    override fun formatOutputLine(rawLine: String): String =
        GeminiLog(mapper).run { listOf(line(rawLine), end()).filter { it.isNotEmpty() }.joinToString("\n") }
}
