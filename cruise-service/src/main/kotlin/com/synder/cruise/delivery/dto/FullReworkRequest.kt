package com.synder.cruise.delivery.dto

/** Body of POST /{id}/full-rework. */
data class FullReworkRequest(
    val fromPhase: String,
    val comment: String? = null,
    val repos: List<String>? = null,
)
