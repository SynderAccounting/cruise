package com.synder.cruise.delivery.dto

import java.time.Instant

data class ClaudeOrganizationSubscription(
    /** Whether the organization has a token row of its own. */
    val configured: Boolean,
    /** Where its sessions' token comes from: `ORG` (its row), or null — no subscription. */
    val source: String?,
    val last4: String?,
    val owner: String?,
    /** When its token row was last written. */
    val updatedAt: Instant?,
    val pause: ClaudePauseInfo?,
)
