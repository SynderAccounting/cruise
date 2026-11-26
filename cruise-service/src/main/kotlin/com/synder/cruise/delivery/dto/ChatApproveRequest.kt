package com.synder.cruise.delivery.dto

data class ChatApproveRequest(
    val action: String, // SAVE_DOC | START_PHASE | CREATE_TASK
    val title: String? = null, // Jira summary/title (CREATE_TASK)
    val description: String? = null, // edited generated summary → Jira description (CREATE_TASK)
    val fields: Map<String, Any?>? = null, // raw field values keyed by customfield id (CREATE_TASK)
    val attachSummary: Boolean = false, // attach chat-summary.md to the created issue (CREATE_TASK)
)
