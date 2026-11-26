package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.IntegrationKeys

/**
 * What a project's Claude runs sign in with: its subscription's token, or its Anthropic API key —
 * the one its method names ([ClaudeCredentials.methodFor]), and where it was found. A pause of Claude's credit names it by
 * its [fingerprint], whichever it is.
 */
class ClaudeCredential(
    val method: AuthMethod,
    /** The token or the key itself: what goes into the run's environment under [variable], and nowhere else. */
    val secret: String,
    val source: ClaudeSubscription.Source,
    /** Whose monthly credit a subscription draws, as the organization wrote it down; null for an API key, or when nobody did. */
    val owner: String?,
) {
    /** The environment variable the CLI reads it from: `CLAUDE_CODE_OAUTH_TOKEN` for a subscription, `ANTHROPIC_API_KEY` for a key. */
    val variable: String get() = variableOf(method)

    /** The first 16 hex digits of its SHA-256 ([ClaudeSubscription.fingerprintOf]): what a pause of it is recorded under. */
    val fingerprint: String get() = ClaudeSubscription.fingerprintOf(secret)

    /** Its last four characters — all a page or a log line ever shows of it. */
    val last4: String get() = secret.takeLast(LAST_SHOWN)

    /** Never the secret. */
    override fun toString(): String = "ClaudeCredential(method=$method, source=$source, …$last4)"

    companion object {
        private const val LAST_SHOWN = 4

        /** The variable a credential of [method] goes under. */
        fun variableOf(method: AuthMethod): String =
            when (method) {
                AuthMethod.SUBSCRIPTION -> IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN
                AuthMethod.API_KEY -> IntegrationKeys.ANTHROPIC_API_KEY
            }
    }
}
