package com.synder.cruise.sources.collector.repository

import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface SourceSnapshotRepository : JpaRepository<SourceSnapshot, UUID> {
    /** The task's snapshots, newest first. */
    fun findByTaskIdOrderByNumberDesc(taskId: UUID): List<SourceSnapshot>

    fun findFirstByTaskIdOrderByNumberDesc(taskId: UUID): SourceSnapshot?

    fun findByTaskIdAndNumber(
        taskId: UUID,
        number: Int,
    ): SourceSnapshot?

    /** The task's snapshot in one of [statuses] — for the active ones there is at most one. */
    fun findFirstByTaskIdAndStatusIn(
        taskId: UUID,
        statuses: Collection<SnapshotStatus>,
    ): SourceSnapshot?

    /** The snapshots [requestedBy] asked for on [taskId] with [trigger] since [after] — what a run's refreshes are counted by. */
    fun countByTaskIdAndTriggerAndRequestedByAndQueuedAtAfter(
        taskId: UUID,
        trigger: SnapshotTrigger,
        requestedBy: String,
        after: Instant,
    ): Long

    /** The task's newest snapshot in one of [statuses] — the newest finished one, for the readers. */
    fun findFirstByTaskIdAndStatusInOrderByNumberDesc(
        taskId: UUID,
        statuses: Collection<SnapshotStatus>,
    ): SourceSnapshot?

    fun findByStatusIn(statuses: Collection<SnapshotStatus>): List<SourceSnapshot>

    /** The task's highest snapshot number, 0 when it has none. */
    @Query("select coalesce(max(s.number), 0) from SourceSnapshot s where s.taskId = :taskId")
    fun lastNumber(taskId: UUID): Int

    /**
     * QUEUED → COLLECTING for exactly one caller: the answer is 1 for the one thread that got it, 0 for any other — and for
     * a snapshot that is gone or no longer queued.
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query(
        "update SourceSnapshot s set s.status = com.synder.cruise.sources.collector.domain.SnapshotStatus.COLLECTING, " +
            "s.startedAt = :at, s.updatedAt = :at " +
            "where s.id = :id and s.status = com.synder.cruise.sources.collector.domain.SnapshotStatus.QUEUED",
    )
    fun claim(
        id: UUID,
        at: Instant,
    ): Int

    /** The snapshots of tasks finished before [cutoff] — past the days a finished task keeps them. */
    @Query("select s from SourceSnapshot s, DeliveryTask t where t.id = s.taskId and t.completedAt < :cutoff")
    fun ofTasksCompletedBefore(cutoff: Instant): List<SourceSnapshot>
}
