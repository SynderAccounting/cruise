package com.synder.cruise.notifications.slack.repository

import java.util.UUID

/** The project a question of a channel belongs to — read before any project is open, so by a query that names the organization. */
interface SlackQuestionTarget {
    val projectId: UUID
    val questionId: UUID
}
