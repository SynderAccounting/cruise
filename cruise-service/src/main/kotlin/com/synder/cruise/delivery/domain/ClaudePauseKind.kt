package com.synder.cruise.delivery.domain

/**
 * Why a Claude credential is paused ([ClaudeCreditPause.kind]), each with its own sentence
 * ([com.synder.cruise.delivery.engine.ClaudeCreditPauses.sentence]) and its own way of ending by itself.
 */
enum class ClaudePauseKind {
    /** A subscription's usage limit or credit ran out: ends at the reset time the CLI gave, or after the retry minutes, doubling. */
    USAGE_LIMIT,

    /** An API key's credit balance ran out: ends after the retry minutes, doubling while it keeps running out, or when the key is replaced. */
    CREDIT,

    /** The API refused an API key as invalid: ends only when a manager replaces the key or resumes it. */
    INVALID_KEY,

    /** An API key's rate limit, which the CLI gave up retrying: a short pause — the retry minutes. */
    RATE_LIMIT,

    /**
     * The API refused a subscription's token — not an OAuth token at all, or one it does not know: ends only when a manager
     * replaces the token or resumes it.
     */
    INVALID_TOKEN,
}
