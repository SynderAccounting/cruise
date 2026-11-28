package com.synder.cruise.notifications.slack.domain

import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/** A task's private Slack channel ([TaskSlackChannelsService]): open while [archivedAt] is null. */
@Entity
@Table(name = "task_slack_channels")
class TaskSlackChannel(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Column(name = "channel_id", nullable = false, updatable = false, length = 32)
    val channelId: String,
    @Column(name = "channel_name", nullable = false, updatable = false, length = 80)
    val channelName: String,
    @Column(name = "archived_at")
    var archivedAt: Instant? = null,
) : ProjectScopedEntity()
