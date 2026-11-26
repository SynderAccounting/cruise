package com.synder.cruise.delivery.dto

/**
 * What the signed-in person may do on the Agents tab. Sent so the UI enforces one set of rules rather
 * than a second copy of the role-to-phase mapping that would drift from the server's.
 */
data class AgentPermissions(
    /**
     * Despite the name: true when the caller is the organization's MANAGER, not the platform's ADMIN — kept as
     * `isAdmin` because the UI reads it as `perms.isAdmin`.
     */
    val isAdmin: Boolean,
    val myEmail: String?,
    val allowedPhases: List<String>,
)
