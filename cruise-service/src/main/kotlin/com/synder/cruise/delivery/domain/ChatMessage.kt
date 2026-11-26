package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/** One message in a [Chat]. [phase] is the task's phase when it was sent (null for standalone chats). */
@Entity
@Table(name = "chat_messages")
class ChatMessage(
    @Column(name = "chat_id", nullable = false)
    val chatId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val role: ChatMessageRole,
    @Column(length = 20)
    val phase: String? = null,
    @Column(nullable = false, columnDefinition = "text")
    val content: String,
    /** Who wrote it — the user's email for USER messages; null for the agent/system and legacy rows. */
    @Column(length = 200)
    val author: String? = null,
) : ProjectScopedEntity()
