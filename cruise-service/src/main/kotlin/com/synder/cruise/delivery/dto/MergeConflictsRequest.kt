package com.synder.cruise.delivery.dto

/** Body of POST /{id}/merge-conflicts: the repository whose pull request conflicts with the base branch. */
data class MergeConflictsRequest(
    val repo: String,
)
