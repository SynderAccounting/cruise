package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.ChatMessage
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface ChatMessageRepository : JpaRepository<ChatMessage, UUID> {
    fun findByChatIdOrderByCreatedAtAsc(chatId: UUID): List<ChatMessage>

    fun countByChatId(chatId: UUID): Long

    fun deleteByChatId(chatId: UUID)
}
