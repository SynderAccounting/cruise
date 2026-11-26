package com.synder.cruise.delivery.dto

import java.time.Instant

/** The organization's Anthropic API key: never the key, its last four characters only. */
data class ClaudeOrganizationApiKey(
    /** Whether the organization has a key row of its own, set. */
    val configured: Boolean,
    val last4: String?,
    /** When its key row was last written. */
    val updatedAt: Instant?,
    val pause: ClaudePauseInfo?,
)
