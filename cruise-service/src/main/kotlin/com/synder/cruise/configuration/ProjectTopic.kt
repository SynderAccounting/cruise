package com.synder.cruise.configuration

import java.util.UUID

/** What a topic the server writes to says: its project, and the chat when it is a chat's. */
data class ProjectTopic(
    val projectId: UUID,
    val chatId: UUID?,
)
