package com.synder.cruise.security.dto

import com.synder.cruise.tenancy.domain.InvitationStatus
import java.time.Instant

/**
 * One invitation as the organization's Invitations tab shows it ([InvitationListItem], field for field), and whether the
 * project's page may resend, renew or revoke it ([editable]): only one of its own kind — the organization role MEMBER and
 * this project alone. Any other, a manager's invitation included, is shown read-only.
 */
data class ProjectInvitationItem(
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
    val editable: Boolean,
) {
    companion object {
        /** [item] of the organization's tab, as a project's page lists it. */
        fun of(
            item: InvitationListItem,
            editable: Boolean,
        ) = ProjectInvitationItem(
            id = item.id,
            email = item.email,
            orgRole = item.orgRole,
            status = item.status,
            projects = item.projects,
            invitedBy = item.invitedBy,
            createdAt = item.createdAt,
            expiresAt = item.expiresAt,
            sentAt = item.sentAt,
            sendCount = item.sendCount,
            statusChangedAt = item.statusChangedAt,
            editable = editable,
        )
    }
}
