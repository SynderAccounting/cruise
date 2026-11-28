package com.synder.cruise.delivery.dto

data class ChatSummary(
    val id: String,
    val taskId: String?,
    val issueKey: String?,
    val createdBy: String?,
    val title: String,
    val repoTargets: List<String>,
    val turnStatus: String,
    val status: String,
    val messageCount: Long,
    val updatedAt: String?,
)
