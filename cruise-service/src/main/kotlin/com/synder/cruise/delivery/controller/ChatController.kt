package com.synder.cruise.delivery.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.dto.ChatApproveRequest
import com.synder.cruise.delivery.dto.ChatApproveResponse
import com.synder.cruise.delivery.dto.ChatMessageResponse
import com.synder.cruise.delivery.dto.ChatModelsResponse
import com.synder.cruise.delivery.dto.ChatResponse
import com.synder.cruise.delivery.dto.ChatSummary
import com.synder.cruise.delivery.dto.ChatSummaryResponse
import com.synder.cruise.delivery.dto.CreateChatRequest
import com.synder.cruise.delivery.dto.PostChatMessageRequest
import com.synder.cruise.delivery.dto.SetChatModeRequest
import com.synder.cruise.delivery.dto.TaskCreateFormResponse
import com.synder.cruise.delivery.service.ChatService
import com.synder.cruise.delivery.service.TaskActionGuard
import java.util.UUID
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api")
class ChatController(
    private val chatService: ChatService,
    /** Somebody with no project role chats with nobody; a chat's Start phase is an action on its task. */
    private val actionGuard: TaskActionGuard,
) {
    /** The single chat for a delivery task, or 204 if none exists yet (opening the tab must not create one). */
    @GetMapping("/delivery/{id}/chat")
    fun taskChat(
        @PathVariable id: UUID,
    ): ResponseEntity<ChatResponse> {
        val chat = chatService.findForTask(id) ?: return ResponseEntity.noContent().build()
        return ResponseEntity.ok(chat)
    }

    /** Post a message to a task chat, lazily creating it on the first message. */
    @PostMapping("/delivery/{id}/chat/messages")
    @Audited(action = "chat message", module = "delivery")
    fun postTaskMessage(
        @PathVariable id: UUID,
        @RequestBody body: PostChatMessageRequest,
    ): ResponseEntity<ChatMessageResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(chatService.postMessageToTask(id, body.content, body.engine, body.model))
    }

    @GetMapping("/chat/{chatId}")
    fun chat(
        @PathVariable chatId: UUID,
    ): ResponseEntity<ChatResponse> = ResponseEntity.ok(chatService.getChat(chatId))

    @PostMapping("/chat/{chatId}/messages")
    @Audited(action = "chat message", module = "delivery")
    fun postMessage(
        @PathVariable chatId: UUID,
        @RequestBody body: PostChatMessageRequest,
    ): ResponseEntity<ChatMessageResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(chatService.postMessage(chatId, body.content))
    }

    /** Create task from a chat, or Start phase with its brief — the latter an action on the chat's task, at the phase it is in. */
    @PostMapping("/chat/{chatId}/approve")
    @Audited(action = "chat approve", module = "delivery")
    fun approve(
        @PathVariable chatId: UUID,
        @RequestBody body: ChatApproveRequest,
    ): ResponseEntity<ChatApproveResponse> {
        actionGuard.requireMayActInProject()
        if (body.action.equals(START_PHASE, ignoreCase = true)) {
            chatService.getChat(chatId).taskId?.let { actionGuard.requireMayActOn(UUID.fromString(it)) }
        }
        return ResponseEntity.ok(chatService.approve(chatId, body))
    }

    @GetMapping("/chat/create-task-fields")
    fun createTaskFields(): ResponseEntity<TaskCreateFormResponse> = ResponseEntity.ok(chatService.taskCreateForm())

    @PostMapping("/chat/{chatId}/summary")
    @Audited(action = "chat summary", module = "delivery")
    fun summary(
        @PathVariable chatId: UUID,
    ): ResponseEntity<ChatSummaryResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(chatService.generateSummary(chatId))
    }

    /**
     * The conversation's brief as a file, shaped like the phase-document download: an attachment with a name.
     * The Approve menu fetches it through the API client, with the access token like any API call, and saves
     * it under that name.
     */
    @GetMapping("/chat/{chatId}/brief.md", produces = [MediaType.TEXT_MARKDOWN_VALUE])
    fun brief(
        @PathVariable chatId: UUID,
    ): ResponseEntity<String> {
        val brief = chatService.briefDownload(chatId)
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${brief.fileName}\"")
            .body(brief.markdown)
    }

    /** What a new chat can be started on: the engines the project has connected that run chats, with the models offered for each. */
    @GetMapping("/chat/models")
    fun chatModels(): ResponseEntity<ChatModelsResponse> = ResponseEntity.ok(chatService.models())

    @GetMapping("/chat")
    fun listChats(): ResponseEntity<List<ChatSummary>> = ResponseEntity.ok(chatService.listChats())

    @PostMapping("/chat")
    @Audited(action = "create chat", module = "delivery")
    fun createChat(
        @RequestBody body: CreateChatRequest,
    ): ResponseEntity<ChatResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.status(HttpStatus.CREATED).body(chatService.createStandalone(body.title, body.repos, body.engine, body.model))
    }

    @DeleteMapping("/chat/{chatId}")
    @Audited(action = "delete chat", module = "delivery")
    fun deleteChat(
        @PathVariable chatId: UUID,
    ): ResponseEntity<Void> {
        actionGuard.requireMayActInProject()
        chatService.deleteChat(chatId)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/chat/{chatId}/mode")
    @PreAuthorize("hasAnyRole('MANAGER', 'LEAD', 'PROJECT_MANAGER')")
    @Audited(action = "chat edit mode", module = "delivery")
    fun setMode(
        @PathVariable chatId: UUID,
        @RequestBody body: SetChatModeRequest,
    ): ResponseEntity<ChatResponse> = ResponseEntity.ok(chatService.setEditMode(chatId, body.editMode))

    private companion object {
        /** The approve action that starts the chat's task's phase ([ChatApproveRequest.action]). */
        const val START_PHASE = "START_PHASE"
    }
}
