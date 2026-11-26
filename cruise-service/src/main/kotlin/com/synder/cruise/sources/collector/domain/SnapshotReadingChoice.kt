package com.synder.cruise.sources.collector.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.TenantId

/** A task switched on to have its phases read its snapshot, while `sources.phases` says per-task: by whom, and when. */
@Entity
@Table(name = "task_snapshot_reading")
class SnapshotReadingChoice(
    @Id
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Column(name = "chosen_by", nullable = false, updatable = false)
    val chosenBy: String,
    @Column(name = "chosen_at", nullable = false, updatable = false)
    val chosenAt: Instant = Instant.now(),
) {
    /** The project the choice belongs to — filled and filtered by Hibernate, as on every row of a project's data. */
    @TenantId
    @Column(name = "project_id", nullable = false, updatable = false)
    var projectId: UUID? = null
}
