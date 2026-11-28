package com.synder.cruise.audit.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "audit_logs")
class AuditLog(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
    @Column(nullable = false, length = 100)
    val username: String,
    @Column(nullable = false, length = 100)
    val action: String,
    @Column(length = 50)
    val module: String? = null,
    @Column(length = 50)
    val targetEntity: String? = null,
    @Column(length = 100)
    val targetId: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val outcome: AuditOutcome = AuditOutcome.SUCCESS,
    @Column(length = 2000)
    val details: String? = null,
    @Column(nullable = false)
    val timestamp: Instant = Instant.now(),
    /** The organization the action was taken in; null for the platform's own. */
    @Column(name = "org_id")
    val orgId: UUID? = null,
    /** The project it was taken in, when there was one. */
    @Column(name = "project_id")
    val projectId: UUID? = null,
)
