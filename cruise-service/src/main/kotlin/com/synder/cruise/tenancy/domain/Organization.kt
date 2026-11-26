package com.synder.cruise.tenancy.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * A customer of the portal: its people, connections and subscription. Its work lives in its [Project]s.
 *
 * `@DynamicUpdate`: a save writes the columns it changed and no others, so a manager's rename of the organization, or the
 * last member's leave that closes it, cannot write back the session limit, the status, the local-sessions switch or the
 * outbound exemption it read before a platform admin changed them.
 */
@Entity
@Table(name = "organizations")
@DynamicUpdate
class Organization(
    @Column(nullable = false, unique = true, length = 63)
    val slug: String,
    @Column(nullable = false, length = 200)
    var name: String,
    @Column(length = 255)
    var website: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: OrganizationStatus = OrganizationStatus.PENDING,
    /**
     * How many agent sessions it may hold at once on this server, of its own
     * ([com.synder.cruise.delivery.service.OrganizationSessionLimits]), 1 or more; null for none of its own — the
     * server's limit alone, and no cap of its Chat turns. [NEW_SESSION_LIMIT] unless said otherwise, so null is only
     * ever written on purpose: by a platform admin on the organization's admin page, or by a migration. A new organization
     * has 1 until that admin gives it more.
     */
    @Column(name = "session_limit")
    var sessionLimit: Int? = NEW_SESSION_LIMIT,
    @Column(name = "local_sessions", nullable = false)
    var localSessions: Boolean = false,
    /** Whether the organization has the QA flow — off unless turned on; flipped by SQL, never by a page. */
    @Column(name = "qa_enabled", nullable = false)
    var qaEnabled: Boolean = false,
    /**
     * Whether its work may reach any address, not only public https ones ([com.synder.cruise.integration.OutboundAddressPolicy]):
     * off unless a platform admin turns it on on the organization's page.
     */
    @Column(name = "outbound_exempt", nullable = false)
    var outboundExempt: Boolean = false,
    /**
     * Whether its projects may run Codex and Gemini by subscription — a login kept on this server, in a project's HOME —
     * rather than by their API keys ([com.synder.cruise.delivery.engine.EngineSubscriptionPolicy]):
     * off unless a platform admin turns it on on the organization's page.
     */
    @Column(name = "engine_subscriptions", nullable = false)
    var engineSubscriptions: Boolean = false,
    /**
     * Whether it closes — ARCHIVED, its projects archived — when its only member leaves it or a platform admin deletes
     * that member's account ([com.synder.cruise.security.service.MembershipRemovalService]). Off, its last manager stays
     * its last manager and it stays open. On unless said otherwise; turned off by SQL, never by a page.
     */
    @Column(name = "closes_with_last_member", nullable = false)
    val closesWithLastMember: Boolean = true,
    /**
     * Whether the sidebar offers it its Get started checklist while a step is left
     * ([com.synder.cruise.security.service.OrgChecklistService]); the page itself is any manager's either way. On unless
     * said otherwise; turned off by SQL, never by a page.
     */
    @Column(name = "checklist_suggested", nullable = false)
    val checklistSuggested: Boolean = true,
    @Column(name = "created_by")
    val createdBy: UUID? = null,
    @Column(name = "status_reason", length = 500)
    var statusReason: String? = null,
    /** When [status] last changed — made ACTIVE by the wizard, suspended or resumed by a platform admin; null when it never changed. */
    @Column(name = "status_changed_at")
    var statusChangedAt: Instant? = null,
    /** Who changed it then; null for a change recorded without a person, or by someone whose account is gone. */
    @Column(name = "status_changed_by")
    var statusChangedBy: UUID? = null,
) : BaseEntity() {
    companion object {
        /** The concurrent sessions a new organization starts with: one; more on request, from a platform admin. */
        const val NEW_SESSION_LIMIT = 1
    }
}
