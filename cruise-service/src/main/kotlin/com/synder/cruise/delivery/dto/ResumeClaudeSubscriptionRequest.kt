package com.synder.cruise.delivery.dto

import java.util.UUID

/**
 * Resume: the organization's subscription — or its API key, [method] `API_KEY` — or [projectId]'s credential in use, its own
 * or its organization's.
 */
data class ResumeClaudeSubscriptionRequest(
    val projectId: UUID? = null,
    /** `SUBSCRIPTION` or `API_KEY`: which credential to resume; unset, the organization's subscription or the project's in use. */
    val method: String? = null,
)
