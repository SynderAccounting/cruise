package com.synder.cruise.security.dto

import com.synder.cruise.tenancy.domain.InvitationStatus
import java.time.Instant

/** One invitation as the Invitations tab shows it. [status] is EXPIRED for one past its expiry, whether written yet or not. */
data class InvitationListItem(
    val id: String,
    val email: String,
    val orgRole: OrgRole,
    val status: InvitationStatus,
    /** Its live projects, in the organization's order, with the roles each gives. */
    val projects: List<InvitationProjectView>,
    /** Who invited them; null when that account is gone. */
    val invitedBy: InvitedBy?,
    val createdAt: Instant?,
    val expiresAt: Instant,
    val sentAt: Instant?,
    val sendCount: Int,
    val statusChangedAt: Instant?,
)
