package com.synder.cruise.delivery.dto

/**
 * Organization settings → Connections → AI Engine API (`GET /api/org/claude`): the organization's subscription, its API key, the method its
 * projects run Claude by, and the projects themselves. Never the token or the key: their last four characters only.
 */
data class ClaudeSubscriptionView(
    val organization: ClaudeOrganizationSubscription,
    val projects: List<ClaudeProjectSubscription>,
    /**
     * How the organization's projects run Claude unless one says otherwise: `SUBSCRIPTION` or `API_KEY` — its Defaults for
     * projects' `delivery.engine-auth`, the subscription when that names none. Set there, never here.
     */
    val method: String = "SUBSCRIPTION",
    val apiKey: ClaudeOrganizationApiKey? = null,
)
