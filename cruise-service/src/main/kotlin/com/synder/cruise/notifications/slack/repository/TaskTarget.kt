package com.synder.cruise.notifications.slack.repository

import java.util.UUID

/** A task and the project it belongs to — read before any project is open, so by a query that names the organization. */
interface TaskTarget {
    val projectId: UUID
    val taskId: UUID
}
