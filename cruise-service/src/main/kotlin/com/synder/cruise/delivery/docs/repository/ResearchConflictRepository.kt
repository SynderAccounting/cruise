package com.synder.cruise.delivery.docs.repository

import com.synder.cruise.delivery.docs.domain.ResearchConflict
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface ResearchConflictRepository : JpaRepository<ResearchConflict, UUID> {
    fun findFirstByTaskIdOrderByCreatedAtDesc(taskId: UUID): ResearchConflict?

    /** Every row of each of [taskIds], newest first, in one statement: the conflicts of a page of cards. */
    fun findByTaskIdInOrderByCreatedAtDesc(taskIds: Collection<UUID>): List<ResearchConflict>
}
