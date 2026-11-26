package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * A task log that was replaced whole, kept for as long as the task: [phase] is whose log it was, [epoch] the log epoch it
 * had, [reason] why it went. Written only by [com.synder.cruise.delivery.service.TaskLog.replace], in the statement
 * that replaces the log; read-only here.
 */
@Entity
@Table(name = "delivery_task_log_archive")
class DeliveryLogArchive(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    val phase: DeliveryPhase,
    @Column(nullable = false, updatable = false)
    val epoch: Int,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    val reason: LogArchiveReason,
    @Column(name = "log_text", nullable = false, columnDefinition = "text", updatable = false)
    val logText: String,
    @Column(name = "log_length", nullable = false, updatable = false)
    val logLength: Int,
) : ProjectScopedEntity()
