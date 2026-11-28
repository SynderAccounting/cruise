package com.synder.cruise.security.dto

import java.time.Instant

/**
 * One organization on its platform admin page: the list row's fields — but [projects], which
 * here lists them — and who changed its status last, its people counted, its agents counted, whether each connection is set
 * (never a value), and its projects. Metadata only: names, emails, counts, statuses, dates and booleans.
 */
data class AdminOrganizationDetail(
    val id: String,
    val name: String,
    val website: String?,
    val status: String,
    val statusReason: String?,
    val statusChangedAt: Instant?,
    /** Who changed [status] last, by address; null when it never changed, or once their account is gone. */
    val statusChangedBy: String?,
    val localSessions: Boolean,
    val qaEnabled: Boolean,
    /** Whether its work may reach any address, not only public https ones (`outbound_exempt`). */
    val outboundExempt: Boolean,
    /** Whether its projects may run Codex and Gemini by subscription, a login kept on this server (`engine_subscriptions`). */
    val engineSubscriptions: Boolean,
    /** How many agent sessions it may hold at once on this server, of its own (`session_limit`); null for the server's limit alone. */
    val sessionLimit: Int?,
    /** The server's own limit (`delivery.max-concurrent-sessions`), which holds whatever [sessionLimit] says. */
    val platformSessionLimit: Int,
    /** The session slots it holds on this server now: its live sessions and the starts being prepared. */
    val sessionsInUse: Int,
    val firstProject: AdminFirstProject?,
    val members: Int,
    val managers: List<AdminManager>,
    val createdAt: Instant?,
    val createdBy: String?,
    val people: AdminOrganizationPeople,
    val agents: AdminAgentCounts,
    val connections: AdminConnections,
    /** Every integration the platform may restrict, in the catalog's order: restricted now or not, allowed to it or not. */
    val integrations: List<AdminOrganizationIntegration>,
    /** Live first, then archived; each oldest first. */
    val projects: List<AdminOrganizationProject>,
)
