package com.synder.cruise.delivery.needshuman.repository

import com.synder.cruise.delivery.needshuman.domain.NeedsHumanDecision
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface NeedsHumanFlagRepository : JpaRepository<NeedsHumanFlag, UUID> {
    /** Settles flag [id] only while nobody has settled it: 1 when this did, 0 when somebody had already. */
    @Modifying
    @Transactional
    @Query(
        "UPDATE NeedsHumanFlag f SET f.clearedAt = :at, f.clearedBy = :by, f.decision = :decision, f.comment = :comment, " +
            "f.updatedAt = :at WHERE f.id = :id AND f.clearedAt IS NULL",
    )
    fun settleIfOpen(
        id: UUID,
        decision: NeedsHumanDecision,
        by: String,
        comment: String?,
        at: Instant,
    ): Int

    fun existsByTaskIdAndClearedAtIsNull(taskId: UUID): Boolean

    fun findByTaskIdAndClearedAtIsNullOrderByCreatedAtAsc(taskId: UUID): List<NeedsHumanFlag>

    /** The unsettled flags of each of [taskIds], oldest first, in one statement: the flags of a page of cards. */
    fun findByTaskIdInAndClearedAtIsNullOrderByCreatedAtAsc(taskIds: Collection<UUID>): List<NeedsHumanFlag>

    /** The flags of [reason] each of [taskIds] had settled as [decision], in one statement: what a page of cards counts. */
    fun findByTaskIdInAndReasonAndDecision(
        taskIds: Collection<UUID>,
        reason: NeedsHumanReason,
        decision: NeedsHumanDecision,
    ): List<NeedsHumanFlag>

    /** The project's unsettled flags of [reason]. */
    fun findByReasonAndClearedAtIsNull(reason: NeedsHumanReason): List<NeedsHumanFlag>

    fun findByTaskIdAndDecisionOrderByClearedAtDesc(
        taskId: UUID,
        decision: NeedsHumanDecision,
    ): List<NeedsHumanFlag>

    fun findByTaskIdAndReason(
        taskId: UUID,
        reason: NeedsHumanReason,
    ): List<NeedsHumanFlag>

    fun existsByTaskIdAndReasonAndCreatedAtAfter(
        taskId: UUID,
        reason: NeedsHumanReason,
        after: Instant,
    ): Boolean
}
