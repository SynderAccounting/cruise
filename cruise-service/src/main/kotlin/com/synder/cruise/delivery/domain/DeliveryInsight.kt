package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

@Entity
@Table(name = "delivery_insights")
class DeliveryInsight(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val phase: DeliveryPhase,
    @Column(nullable = false, length = 100)
    val source: String,
    @Column(nullable = false, columnDefinition = "text")
    val summary: String,
) : ProjectScopedEntity()
