package com.synder.cruise.delivery.dto

/** What Close as done did: [done] step by step, [warnings] what it could not do, and the task as it is now. */
data class CloseTaskResponse(
    val task: DeliveryTaskResponse,
    val done: List<String>,
    val warnings: List<String>,
)
