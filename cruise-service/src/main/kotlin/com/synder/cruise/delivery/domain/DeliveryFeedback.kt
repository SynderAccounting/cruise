package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

@Entity
@Table(name = "delivery_feedback")
class DeliveryFeedback(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val phase: DeliveryPhase,
    @Column(length = 200)
    val author: String? = null,
    @Column(nullable = false, columnDefinition = "text")
    val comment: String,
    /** Repositories this change request applied to — CSV, null when it applied to all of them. */
    @Column(length = 1000)
    val repos: String? = null,
) : ProjectScopedEntity()
