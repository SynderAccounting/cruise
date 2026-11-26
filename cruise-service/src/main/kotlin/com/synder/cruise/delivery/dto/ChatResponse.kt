package com.synder.cruise.delivery.dto

data class ChatResponse(
    val id: String,
    val taskId: String?,
    /** The linked task's Jira key — what a UI can build a task link from. Null for a standalone idea. */
    val issueKey: String?,
    /** Who started the session — standalone ones are only visible to them, to MANAGER and to the project's PROJECT_MANAGER. */
    val createdBy: String?,
    val title: String,
    val repoTargets: List<String>,
    val turnStatus: String,
    val status: String,
    val editMode: Boolean,
    val messages: List<ChatMessageResponse>,
    /** The engine the chat was started on, as the page names it — "Claude"; null for a chat started before one could be picked. */
    val engineName: String? = null,
    /** The model the chat was started on; null: the one the CLI takes by itself. */
    val model: String? = null,
    /** Why the chat cannot be switched to edit mode — it answers on an engine that only reads; null when it can. */
    val editModeRefusal: String? = null,
)
