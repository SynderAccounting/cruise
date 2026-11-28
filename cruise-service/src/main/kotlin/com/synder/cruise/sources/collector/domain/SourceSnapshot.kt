package com.synder.cruise.sources.collector.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import com.synder.cruise.sources.collector.SnapshotFolder
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * One collection of a task's sources ([com.synder.cruise.sources.collector.service.SourceCollectorService]): numbered from 1 per
 * task, its files in `snap-<number>/` ([SnapshotFolder]), its contents in [SourceItem]s. A snapshot never changes once it
 * is collected — the next Refresh is the next snapshot — so every phase that reads one reads the same task.
 */
@Entity
@Table(name = "source_snapshots")
@DynamicUpdate
class SourceSnapshot(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Column(nullable = false, updatable = false)
    val number: Int,
    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_kind", nullable = false, updatable = false, length = 20)
    val trigger: SnapshotTrigger,
    /** Who asked: a person's email, "phase start", "full rework". */
    @Column(name = "requested_by", nullable = false, updatable = false)
    val requestedBy: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: SnapshotStatus = SnapshotStatus.QUEUED,
    /** Why the collection failed; null otherwise. */
    @Column(columnDefinition = "text")
    var error: String? = null,
    /** The issue's `updated` when it was read — what a later phase start compares Jira against. */
    @Column(name = "jira_updated_at")
    var jiraUpdatedAt: Instant? = null,
    /** When a phase start found the issue changed since; the snapshot itself stays as it was. */
    @Column(name = "stale_since")
    var staleSince: Instant? = null,
    @Column(name = "queued_at", nullable = false, updatable = false)
    val queuedAt: Instant = Instant.now(),
    @Column(name = "started_at")
    var startedAt: Instant? = null,
    @Column(name = "finished_at")
    var finishedAt: Instant? = null,
) : ProjectScopedEntity() {
    /** Ends the collection as [status]: READY, PARTIAL, or FAILED with [error]. */
    fun finish(
        status: SnapshotStatus,
        error: String?,
        jiraUpdatedAt: Instant?,
        at: Instant = Instant.now(),
    ) {
        require(!status.active) { "A collection ends READY, PARTIAL or FAILED, not $status" }
        this.status = status
        this.error = error
        this.jiraUpdatedAt = jiraUpdatedAt
        finishedAt = at
    }
}
