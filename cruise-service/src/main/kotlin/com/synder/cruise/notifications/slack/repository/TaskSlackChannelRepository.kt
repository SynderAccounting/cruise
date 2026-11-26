package com.synder.cruise.notifications.slack.repository

import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface TaskSlackChannelRepository : JpaRepository<TaskSlackChannel, UUID> {
    fun findFirstByTaskIdAndArchivedAtIsNull(taskId: UUID): TaskSlackChannel?
}
