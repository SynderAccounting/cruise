package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.TaskBug
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface TaskBugRepository : JpaRepository<TaskBug, UUID> {
    fun findByTaskIdOrderByCreatedAtAsc(taskId: UUID): List<TaskBug>

    fun findByBugKey(bugKey: String): TaskBug?

    fun existsByBugKey(bugKey: String): Boolean
}
