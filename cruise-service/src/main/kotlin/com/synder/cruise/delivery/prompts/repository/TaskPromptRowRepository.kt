package com.synder.cruise.delivery.prompts.repository

import com.synder.cruise.delivery.prompts.domain.TaskPromptRow
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface TaskPromptRowRepository : JpaRepository<TaskPromptRow, UUID> {
    /** Version [version] of task [taskId]'s own text of [promptKey] — the one its snapshot names; null when there is none such. */
    fun findByTaskIdAndPromptKeyAndVersion(
        taskId: UUID,
        promptKey: String,
        version: Int,
    ): TaskPromptRow?

    /** The highest version of task [taskId]'s own text of [promptKey]; null when it was never given one. */
    @Query("SELECT max(r.version) FROM TaskPromptRow r WHERE r.taskId = :taskId AND r.promptKey = :promptKey")
    fun findLatestVersion(
        @Param("taskId") taskId: UUID,
        @Param("promptKey") promptKey: String,
    ): Int?
}
