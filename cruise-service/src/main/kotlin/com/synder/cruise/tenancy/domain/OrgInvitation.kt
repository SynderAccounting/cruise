package com.synder.cruise.tenancy.domain

import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * An invitation of one address ([email], trimmed and in lower case) into organization [orgId]: as a MANAGER
 * ([role]) or a member, with the projects and roles of its [OrgInvitationProject]s. The link's token is never stored — only
 * [tokenHash], the SHA-256 of its bytes in hex — and is replaced by a resend or a new link, which kills the one before.
 * Not a project's data: no tenant filters it.
 */
@Entity
@Table(name = "org_invitations")
class OrgInvitation(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(nullable = false, updatable = false, length = 255)
    val email: String,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "role_id")
    val role: Role? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    var status: InvitationStatus = InvitationStatus.PENDING,
    @Column(name = "token_hash", nullable = false, length = 64)
    var tokenHash: String,
    @Column(name = "invited_by")
    val invitedBy: UUID? = null,
    /** The last issue or reissue of its link, plus [LIFETIME]. */
    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,
    /** When its email was last handed to delivery; null while sending was off every time. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,
    @Column(name = "send_count", nullable = false)
    var sendCount: Int = 0,
    @Column(name = "accepted_by")
    var acceptedBy: UUID? = null,
    @Column(name = "status_changed_at")
    var statusChangedAt: Instant? = null,
    @Column(name = "status_changed_by")
    var statusChangedBy: UUID? = null,
) : BaseEntity() {
    val isManager: Boolean get() = role?.name == Roles.MANAGER

    /** Its status at [at]: a PENDING one past its expiry is EXPIRED, whether that is written yet or not. */
    fun statusAt(at: Instant): InvitationStatus {
        val expired = status == InvitationStatus.PENDING && !at.isBefore(expiresAt)
        return if (expired) InvitationStatus.EXPIRED else status
    }

    /** Whether it may still be accepted at [at]: PENDING and not expired. */
    fun isOpenAt(at: Instant): Boolean = statusAt(at) == InvitationStatus.PENDING

    /** It ends as [status] at [at], by [by] (null when nobody did it — an expiry found). */
    fun close(
        status: InvitationStatus,
        at: Instant,
        by: UUID?,
    ) {
        this.status = status
        statusChangedAt = at
        statusChangedBy = by
    }

    companion object {
        /** How long a link lasts from its last issue: the product's rule, not a setting. */
        val LIFETIME: Duration = Duration.ofDays(7)
    }
}
