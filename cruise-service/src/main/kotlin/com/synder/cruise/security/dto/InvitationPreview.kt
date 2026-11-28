package com.synder.cruise.security.dto

import com.synder.cruise.tenancy.domain.InvitationStatus
import java.time.Instant

/**
 * Invitation A's card. For an invitation that is not PENDING only [status], [organizationName] and [invitedBy] are
 * filled; the rest is null or empty. Nothing here says whether the address has a Cruise account.
 */
data class InvitationPreview(
    val status: InvitationStatus,
    val email: String?,
    val organizationName: String,
    /** False while the organization is suspended (or not active otherwise): it takes no new members. */
    val orgActive: Boolean?,
    val invitedBy: String?,
    val orgRole: OrgRole?,
    val projects: List<InvitationProjectSummary>,
    val expiresAt: Instant?,
    /** The address is a company domain's: its account is made by Google alone. */
    val googleOnly: Boolean?,
)
