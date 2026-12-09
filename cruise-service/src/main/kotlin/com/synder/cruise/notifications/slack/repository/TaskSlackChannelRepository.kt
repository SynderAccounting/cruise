package com.synder.cruise.notifications.slack.repository

import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface TaskSlackChannelRepository : JpaRepository<TaskSlackChannel, UUID> {
    fun findFirstByTaskIdAndArchivedAtIsNull(taskId: UUID): TaskSlackChannel?

    /** The open project's channels not archived yet: the ones whose pinned status Cruise keeps up to date. */
    fun findByArchivedAtIsNull(): List<TaskSlackChannel>

    /**
     * The task whose open channel [channelId] is, among the projects of organization [orgId]: native, since no project is open
     * yet when Slack's event arrives — and so it names the organization itself.
     */
    @Query(
        value =
            "SELECT c.project_id AS projectId, c.task_id AS taskId FROM task_slack_channels c JOIN projects p ON p.id = c.project_id " +
                "WHERE p.org_id = :orgId AND c.channel_id = :channelId AND c.archived_at IS NULL LIMIT 1",
        nativeQuery = true,
    )
    fun findTarget(
        @Param("orgId") orgId: UUID,
        @Param("channelId") channelId: String,
    ): TaskTarget?
}
