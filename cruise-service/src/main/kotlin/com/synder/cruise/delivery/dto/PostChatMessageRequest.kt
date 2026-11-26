package com.synder.cruise.delivery.dto

data class PostChatMessageRequest(
    val content: String,
    /** For a task's first message, which makes its chat: the engine and the model to start it on ([CreateChatRequest]). Ignored once the chat exists. */
    val engine: String? = null,
    val model: String? = null,
)
