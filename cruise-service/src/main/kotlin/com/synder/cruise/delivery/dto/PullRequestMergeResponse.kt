package com.synder.cruise.delivery.dto

/** The answer of POST /{id}/repos/{repo}/merge and POST /{id}/merge: per repository, and the task as it is now. */
data class PullRequestMergeResponse(
    val results: List<PullRequestMergeResult>,
    val task: DeliveryTaskResponse,
)
