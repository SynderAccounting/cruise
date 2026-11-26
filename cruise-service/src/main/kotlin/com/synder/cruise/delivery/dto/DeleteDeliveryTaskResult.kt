package com.synder.cruise.delivery.dto

data class DeleteDeliveryTaskResult(
    val issueKey: String,
    val cascade: Boolean,
    val actions: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)
