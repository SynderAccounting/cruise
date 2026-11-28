package com.synder.cruise.delivery.dto

/** Body of POST /{id}/qa-rework. */
data class QaReworkRequest(
    val comment: String? = null,
    val repos: List<String>? = null,
)
