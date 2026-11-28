package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant

@Entity
@Table(
    name = "delivery_phase_timings",
    uniqueConstraints = [UniqueConstraint(columnNames = ["task_id", "phase"])],
)
class DeliveryPhaseTiming(
    @Column(name = "task_id", nullable = false)
    val taskId: java.util.UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val phase: DeliveryPhase,
    var startedAt: Instant? = null,
    var completedAt: Instant? = null,
) : ProjectScopedEntity()
