package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.security.domain.Roles
import java.util.UUID
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component

/**
 * Who may see a chat, wherever they ask for it: through the HTTP API ([ChatService]), and on the
 * WebSocket topic its replies stream to.
 *
 * A standalone session is private to whoever started it; a MANAGER of the organization sees every session, and a
 * PROJECT_MANAGER every session of their project — chats are per project, and a viewer's roles are those of the project
 * the chat is asked for in. Chats attached to a delivery task are shared team work and stay visible to everyone who can see
 * the task. A standalone chat with no recorded author (never created through a user session) is the managers' only — there
 * is nobody to claim it.
 */
@Component
class ChatVisibility(
    private val chatRepository: ChatRepository,
) {
    /** Whether [viewer] may see [chat]. */
    fun isVisible(
        chat: Chat,
        viewer: Authentication?,
    ): Boolean = isVisible(chat, viewer?.name, viewer.isManager())

    /** Whether [viewer] may see the chat [chatId] names: a chat that does not exist is nobody's to see. */
    fun isVisible(
        chatId: UUID,
        viewer: Authentication?,
    ): Boolean = chatRepository.findById(chatId).orElse(null)?.let { isVisible(it, viewer) } == true

    /**
     * Whether person [email] may see the chat [chatId] names, holding [roles] in the project it is asked in — MANAGER when
     * they manage its organization, and their roles in that project — whatever the request asking holds: a search across a
     * person's projects asks each one with the roles held there ([ProjectLocatorService]). A chat that does not exist is nobody's
     * to see.
     */
    fun isVisible(
        chatId: UUID,
        email: String,
        roles: Set<String>,
    ): Boolean =
        chatRepository.findById(chatId).orElse(null)?.let {
            isVisible(it, email, Roles.MANAGER in roles || Roles.PROJECT_MANAGER in roles)
        } == true

    private fun isVisible(
        chat: Chat,
        name: String?,
        manager: Boolean,
    ): Boolean = chat.taskId != null || manager || (chat.createdBy != null && chat.createdBy == name)

    /** Whether [this] holds MANAGER of the organization, or PROJECT_MANAGER of the project it is asked in. */
    private fun Authentication?.isManager(): Boolean =
        this?.authorities?.any { it.authority == "ROLE_${Roles.MANAGER}" || it.authority == "ROLE_${Roles.PROJECT_MANAGER}" } == true
}
