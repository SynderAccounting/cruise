package com.synder.cruise.delivery.dto

/**
 * Body of POST /{id}/request-changes. [repos] narrows the rework to some of the task's repositories; absent,
 * empty or the complete set means all of them, which is what every client sent before the field existed.
 */
data class RequestChangesRequest(
    val comment: String,
    val repos: List<String>? = null,
)
