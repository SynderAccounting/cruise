package com.synder.cruise.delivery.dto

data class ChatMessageResponse(
    val id: String,
    val role: String,
    val phase: String?,
    val author: String?,
    val content: String,
    val createdAt: String?,
)
