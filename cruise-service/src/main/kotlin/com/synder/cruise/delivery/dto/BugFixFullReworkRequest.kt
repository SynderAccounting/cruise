package com.synder.cruise.delivery.dto

/** Body of POST /{id}/bugs/{bugKey}/full-rework. */
data class BugFixFullReworkRequest(
    val comment: String? = null,
)
