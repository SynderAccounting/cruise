package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryLogArchive
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.LogArchiveReason
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/** Reads the archive of a task's replaced logs; [DeliveryTaskRepository.replaceLog] is what writes it. */
interface DeliveryLogArchiveRepository : JpaRepository<DeliveryLogArchive, UUID> {
    /** Task [taskId]'s archived logs without their text, newest first. */
    @Query(
        "SELECT a.id AS id, a.phase AS phase, a.epoch AS epoch, a.reason AS reason, a.logLength AS logLength, " +
            "a.createdAt AS archivedAt FROM DeliveryLogArchive a WHERE a.taskId = :taskId ORDER BY a.createdAt DESC, a.epoch DESC",
    )
    fun summariesOf(
        @Param("taskId") taskId: UUID,
    ): List<Summary>

    fun findByIdAndTaskId(
        id: UUID,
        taskId: UUID,
    ): DeliveryLogArchive?

    /** A row of [summariesOf]. */
    interface Summary {
        val id: UUID
        val phase: DeliveryPhase
        val epoch: Int
        val reason: LogArchiveReason
        val logLength: Int
        val archivedAt: Instant
    }
}
