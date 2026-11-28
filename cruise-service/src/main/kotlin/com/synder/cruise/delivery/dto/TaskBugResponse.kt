package com.synder.cruise.delivery.dto

data class TaskBugResponse(
    val key: String,
    val summary: String,
    val status: String,
    val issueType: String,
    val assignee: String?,
    val description: String?,
)
