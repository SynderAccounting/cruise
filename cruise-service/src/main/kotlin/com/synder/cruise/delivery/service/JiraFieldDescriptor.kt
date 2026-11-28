package com.synder.cruise.delivery.service

data class JiraFieldDescriptor(
    val fieldId: String,
    val label: String,
    val type: JiraFieldType,
    val required: Boolean,
    val options: List<String>,
    val default: Any?,
)
