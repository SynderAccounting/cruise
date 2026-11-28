package com.synder.cruise.delivery.dto

/** One page of the pipeline list, filtered server-side. */
data class DeliveryTaskPageResponse(
    val items: List<DeliveryTaskResponse>,
    val totalElements: Long,
    val totalPages: Int,
    val page: Int,
)
