package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskTracker
import java.time.Instant
import java.util.UUID

/**
 * A task's own columns and none of its collections — a projection of [com.synder.cruise.delivery.domain.DeliveryTask].
 * A task loads five collections eagerly, a query apiece; a page that counts tasks reads these instead.
 */
interface DeliveryTaskRow {
    val id: UUID?
    val issueKey: String
    val summary: String?
    val phase: DeliveryPhase
    val phaseStatus: PhaseStatus
    val queued: Boolean
    val tracker: TaskTracker
    val createdAt: Instant?
    val startedAt: Instant?
    val completedAt: Instant?
    val startedBy: String?
    val assignee: String?
    val assigneeEmail: String?
    val operatorEmail: String?
}
