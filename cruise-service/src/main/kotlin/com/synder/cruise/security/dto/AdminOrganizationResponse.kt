package com.synder.cruise.security.dto

import java.time.Instant

/**
 * One organization as the platform's administration lists it: metadata only — no setting's value, no task, no
 * log. [createdBy] is the creator's address; [managers] each with a name, their address when they have none.
 */
data class AdminOrganizationResponse(
    val id: String,
    val name: String,
    val website: String?,
    val status: String,
    val statusReason: String?,
    val statusChangedAt: Instant?,
    val localSessions: Boolean,
    val qaEnabled: Boolean,
    /** Whether its work may reach any address, not only public https ones (`outbound_exempt`). */
    val outboundExempt: Boolean,
    /** Whether its projects may run Codex and Gemini by subscription, a login kept on this server (`engine_subscriptions`). */
    val engineSubscriptions: Boolean,
    /** How many agent sessions it may hold at once on this server, of its own (`session_limit`); null for the server's limit alone. */
    val sessionLimit: Int?,
    val projects: AdminProjectCounts,
    /** Its oldest live project; null while it has none. */
    val firstProject: AdminFirstProject?,
    val members: Int,
    val managers: List<AdminManager>,
    val createdAt: Instant?,
    val createdBy: String?,
)
