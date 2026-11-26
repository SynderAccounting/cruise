package com.synder.cruise.delivery.docs.repository

import com.synder.cruise.delivery.docs.domain.ResearchConflict
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface ResearchConflictRepository : JpaRepository<ResearchConflict, UUID> {
    fun findFirstByTaskIdOrderByCreatedAtDesc(taskId: UUID): ResearchConflict?
}
