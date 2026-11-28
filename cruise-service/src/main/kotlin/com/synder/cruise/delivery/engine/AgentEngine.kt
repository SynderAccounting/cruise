package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.CredentialResolver
import java.io.File
import java.util.UUID

/**
 * A provider-specific agent CLI. The session manager owns process lifecycle; an engine owns only the
 * provider-specific bits: argv, stdout formatting, and auth-env injection.
 */
interface AgentEngine {
    /** Stable settings key: "anthropic" | "openai" | "google". */
    val id: String

    /** UI label: "Claude" | "Codex" | "Gemini". */
    val displayName: String

    /**
     * The platform setting that lists the model names Model per phase offers for this engine ([EngineModels]): the names
     * are the vendor's, so no engine carries any.
     */
    val modelsSetting: String

    val supportedAuth: List<AuthMethod>

    /**
     * How a project whose `delivery.engine-auth` names no method for this engine signs it in ([EngineSelector]): the
     * engine's own word, never a guess from [supportedAuth]. Claude's is its subscription, though it runs by an API key too:
     * a project that never chose stays on the subscription. Codex's
     * and Gemini's is their API key. An engine that does not say takes the first method it supports.
     */
    val defaultAuth: AuthMethod
        get() = supportedAuth.first()

    /** Env var holding this engine's API key (for API_KEY auth); null if the engine has no API-key path. */
    val apiKeyEnvVar: String?

    /**
     * Whether this engine's subscription is a login kept on the server — Codex's `~/.codex/auth.json`, Gemini's stored
     * Google login, in a project's HOME — rather than a credential the organization set (Claude's token): such a
     * subscription runs only in an organization the platform allows ([EngineSubscriptionPolicy]).
     */
    val subscriptionIsServerLogin: Boolean
        get() = false

    /** What this engine's API key is called in a sentence: "an OpenAI API key". */
    val apiKeyLabel: String
        get() = "an API key"

    /** Provider-specific argv. `model == null` ⇒ engine default (omit the model flag). */
    fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
    ): List<String>

    /**
     * [buildCommand] for a session that also reads [readDirs] besides its working directory — the snapshot of its task's
     * sources. An engine whose sessions read anywhere already answers the same command.
     */
    fun buildCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
        readDirs: List<String>,
    ): List<String> = buildCommand(prompt, model, maxTurns)

    /**
     * Whether a chat can run on this engine: read-only turns that continue one conversation
     * ([com.synder.cruise.delivery.service.ChatSessionRunner]). Claude runs them its own way — its CLI's list of read
     * tools, and a session it resumes; Codex and Gemini by [chatTurn].
     */
    val runsChats: Boolean
        get() = false

    /**
     * Where this engine's CLI keeps its own files, under HOME — its sign-in, its settings, its logs: what a run that may
     * change nothing of its project still writes ([com.synder.cruise.delivery.process.ReadOnlyRun]).
     */
    val homeState: List<String>
        get() = emptyList()

    /**
     * One turn of a chat, for an engine whose CLI has no read-only mode and whose conversation the portal keeps: the CLI is
     * started anew for each message, with the conversation so far in [prompt], and with every permission it has — inside
     * the session sandbox, with the project's directory read-only, which is what holds the turn to reading
     * ([com.synder.cruise.delivery.process.SandboxLayout.readOnlyProject]). [readDirs] are the repositories it reads beside
     * its working one; [temp] is the run's temporary directory, where a CLI that can leaves its answer. Null for an engine
     * that runs chats its own way, or none.
     */
    fun chatTurn(
        prompt: String,
        model: String?,
        readDirs: List<String>,
        temp: File?,
    ): ChatTurn? = null

    /** Whether [buildReadOnlyCommand] can run this engine with read tools only. */
    val supportsReadOnly: Boolean
        get() = false

    /**
     * Whether a run of this engine that may only read is held to it by the session sandbox — its project's directory
     * mounted read-only ([com.synder.cruise.delivery.process.ReadOnlyRun]), [homeState] kept writable — for an engine whose
     * CLI has no list of read tools to rely on ([supportsReadOnly]). Such a run is the session's own command
     * ([buildCommand]), and reads by its shell.
     */
    val readOnlyBySandbox: Boolean
        get() = false

    /**
     * The argv of a run that may read files and nothing else — no shell, no edit, no commit, no push — in its working
     * directory and in [readDirs]. Null when this engine has no such mode; [EngineSelector.resolveReadOnly] never hands
     * it one.
     */
    fun buildReadOnlyCommand(
        prompt: String,
        model: String?,
        maxTurns: Int,
        readDirs: List<String>,
    ): List<String>? = null

    /**
     * The agent's final answer, whole, when [rawLine] is the event that carries it; null for every other line. The log
     * keeps a shortened copy; a caller that asked a question needs all of it.
     */
    fun resultText(rawLine: String): String? = null

    /**
     * The model the CLI says this run is on, when [rawLine] is the event that says it; null for every other line, and for an
     * engine whose CLI says nothing of it. What a run's record keeps beside the model it asked for, which may be none.
     */
    fun reportedModel(rawLine: String): String? = null

    /**
     * [resultText] for one run — made anew for each, and given its lines in order — for an engine whose answer is no single
     * event: Gemini's arrives in pieces. The last answer a run gives is the one that counts.
     */
    fun answerReader(): AnswerReader = AnswerReader(::resultText)

    /** One raw stdout line → readable log text; "" drops the line. */
    fun formatOutputLine(rawLine: String): String

    /**
     * [formatOutputLine] for one run — made anew for each, and given its lines in order — for an engine whose lines only
     * read well together: Gemini's text arrives in pieces. An engine that says nothing keeps nothing between lines.
     */
    fun outputFormat(): OutputFormat = OutputFormat(::formatOutputLine)

    /** Set provider auth env on the child process per [method]. */
    fun injectAuthEnv(
        env: MutableMap<String, String>,
        creds: CredentialResolver,
        method: AuthMethod,
    )

    /**
     * A watch over one run whose process has [environment] — what [injectAuthEnv] left in it — reading what the run's
     * output says about its sign-in; null when this engine watches nothing. [taskId] is the task whose session it is.
     */
    fun watch(
        environment: Map<String, String>,
        taskId: UUID?,
    ): RunWatch? = null
}

/**
 * A CLI's own words as a chat is told them ([ChatLine.problem]): a stack trace's line and a line of brackets alone are no
 * reason and give null; an error dumped as escaped JSON loses its escapes and its line breaks; what is left is kept short.
 */
internal fun chatProblem(
    raw: String,
    length: Int = CHAT_PROBLEM_LENGTH,
): String? {
    val line = raw.trim()
    if (line.isEmpty() || STACK_LINE.matches(line) || line.all { it in BRACKETS }) return null
    return line
        .replace(ESCAPED_BREAK, " ")
        .replace(ESCAPED_QUOTE, "\"")
        .replace(SPACES, " ")
        .trim()
        .take(length)
        .takeIf { it.isNotEmpty() }
}

/** How much of one reported problem a chat is told. */
const val CHAT_PROBLEM_LENGTH = 220

private val STACK_LINE = Regex("""^at\s.+""")

private val ESCAPED_BREAK = Regex("""\\+[nrt]""")

private val ESCAPED_QUOTE = Regex("""\\+"""")

private val SPACES = Regex("""\s+""")

private const val BRACKETS = "{}[](),;"
