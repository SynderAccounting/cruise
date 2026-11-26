package com.synder.cruise.delivery.dto

data class TaskCreateFieldDto(
    val fieldId: String,
    val label: String,
    val type: String, // text | number | select | repos
    val required: Boolean,
    val options: List<String>,
    val repos: Boolean, // true → pre-fill from the chat's repositories
    val default: Any? = null, // optional pre-fill value for the popup input
)
