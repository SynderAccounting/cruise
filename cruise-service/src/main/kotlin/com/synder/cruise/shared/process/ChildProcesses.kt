package com.synder.cruise.shared.process

import java.util.concurrent.atomic.AtomicBoolean
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * The one way the portal builds a process: with its own environment minus its secrets.
 *
 * Every process it starts (agent sessions, chat turns, AGENTS.md runs, git, npm) would otherwise inherit the database
 * password, the JWT secret and `DATA_ENCRYPTION_KEY` (both key stored credentials) and the Google sign-in secret. An agent
 * runs with every permission and reads text anybody can write, so one injected instruction could send them out; git runs
 * agent code too, through a hook left in the shared `.git/hooks`. A Claude token or API key in the server's environment is
 * withheld as well: a `claude` process gets its own project's credential from
 * [com.synder.cruise.delivery.engine.ClaudeProcessEnvironment].
 *
 * Strip first, add second: what the caller adds afterwards (the owner's `GITHUB_TOKEN`, the git identity, an engine's key)
 * stays. [ProcessHardening] closes reading the portal's environment from `/proc/<pid>/environ`.
 */
object ChildProcesses {
    /** The portal's own configuration, by the prefixes application.yml reads it under, sign-in clients included. */
    private val PORTAL_PREFIXES = listOf("DB_", "JWT_", "GOOGLE_CLIENT_", "GITHUB_SIGN_IN_", "ATLASSIAN_SIGN_IN_", "SPRING_")

    /** Words naming a secret anywhere in a name. ENCRYPTION catches `DATA_ENCRYPTION_KEY`, which no other rule matches. */
    private val SECRET_WORDS = listOf("PASSWORD", "PASSWD", "SECRET", "CREDENTIAL", "PRIVATE_KEY", "ENCRYPTION")

    /** Endings that name a key. Not anywhere in the name: CLAUDE_CODE_API_KEY_HELPER_TTL_MS configures, it holds nothing. */
    private val KEY_ENDINGS = listOf("API_KEY", "APIKEY", "ACCESS_KEY")

    /** A part of the name, between underscores, that names a token. Only that word: MAX_THINKING_TOKENS counts, it holds nothing. */
    private const val TOKEN_PART = "TOKEN"

    private val announced = AtomicBoolean(false)

    fun builder(command: List<String>): ProcessBuilder {
        val inherited = System.getenv()
        if (announced.compareAndSet(false, true)) {
            // Names only, never a value: it tells whoever wonders why an agent does not see a variable.
            val withheld = inherited.keys.filter(::isPortalSecret).sorted()
            logger.info { "processes the portal starts do not inherit: ${withheld.joinToString(", ").ifEmpty { "nothing set" }}" }
        }
        return builder(command, inherited)
    }

    internal fun builder(
        command: List<String>,
        inherited: Map<String, String>,
    ): ProcessBuilder =
        ProcessBuilder(command).also { builder ->
            val environment = builder.environment()
            environment.clear()
            inherited.forEach { (name, value) -> if (!isPortalSecret(name)) environment[name] = value }
        }

    internal fun isPortalSecret(name: String): Boolean {
        val upper = name.uppercase()
        return PORTAL_PREFIXES.any { upper.startsWith(it) } ||
            SECRET_WORDS.any { it in upper } ||
            KEY_ENDINGS.any { upper.endsWith(it) } ||
            TOKEN_PART in upper.split('_')
    }
}
