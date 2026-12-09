package com.synder.cruise.notifications.slack.domain

import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/** A task's Slack channel ([TaskSlackChannelsService]): open while [archivedAt] is null. */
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
    /** The time of the task's status Cruise keeps pinned here — Slack's name for the message; null before it is posted. */
    @Column(name = "status_ts", length = 32)
    var statusTs: String? = null,
    /** A digest of what that status last said: one that did not change is not sent again. */
    @Column(name = "status_digest", length = 64)
    var statusDigest: String? = null,
) : ProjectScopedEntity()
