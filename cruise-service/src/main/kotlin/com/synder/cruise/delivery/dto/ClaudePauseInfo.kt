package com.synder.cruise.delivery.dto

import java.time.Instant

/**
 * An open pause of a Claude credential: since when, when it ends by itself — null when only a manager's resume ends it —,
 * what the CLI said, and why it pauses: `USAGE_LIMIT` or `INVALID_TOKEN` (a subscription's), `CREDIT`, `INVALID_KEY` or
 * `RATE_LIMIT` (an API key's).
 */
data class ClaudePauseInfo(
    val pausedAt: Instant,
    val resumeAt: Instant?,
    val reason: String?,
    val kind: String = "USAGE_LIMIT",
)
