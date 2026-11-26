package com.synder.cruise.delivery.execution.repository

import com.synder.cruise.delivery.execution.domain.SessionPrompt
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface SessionPromptRepository : JpaRepository<SessionPrompt, UUID> {
    fun findByExecutionId(executionId: UUID): SessionPrompt?

    fun findByExecutionIdIn(executionIds: Collection<UUID>): List<SessionPromptHead>
}
