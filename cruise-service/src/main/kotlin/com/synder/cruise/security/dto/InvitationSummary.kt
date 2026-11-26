package com.synder.cruise.security.dto

import java.time.Instant

/** An open invitation of the person asking `/api/auth/me`: no token, no inviter's address. */
data class InvitationSummary(
    val id: String,
    val organizationName: String,
    val invitedBy: String?,
    val orgRole: OrgRole,
    val projects: List<InvitationProjectSummary>,
    val expiresAt: Instant,
)
