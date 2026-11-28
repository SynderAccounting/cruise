package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant

/**
 * One external agent machine/process: who answers for it, which phases it serves, and the SHA-256
 * of its bearer token — the plaintext is shown once at generation and never stored. The phases are
 * also authorization: an agent only lists and claims work for the phases it declared.
 */
@Entity
@Table(name = "delivery_agents")
class DeliveryAgent(
    @Column(nullable = false, length = 100)
    var name: String,
    @Column(name = "owner_email", nullable = false, length = 200)
    var ownerEmail: String,
    /** CSV of phase keys this agent serves — of RESEARCH, DESIGN, PLAN, IMPLEMENT, REVIEW, QA. */
    @Column(nullable = false, length = 200)
    var phases: String,
    @Column(name = "token_hash", length = 64, unique = true)
    var tokenHash: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: AgentStatus = AgentStatus.ACTIVE,
    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,
) : ProjectScopedEntity() {
    fun phasesSet(): Set<String> =
        phases
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
}
