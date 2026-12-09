package com.synder.cruise.security.dto

/**
 * What deleting a project would do, for its dialog: what it holds, counted; its directory under the
 * repositories' base; whether it keeps documents in S3; and what refuses the delete now, by its codes.
 */
data class ProjectDeletionPreview(
    val projectId: String,
    val key: String,
    val name: String,
    val archived: Boolean,
    val counts: ProjectDeletionCounts,
    val directory: String,
    val blockers: List<ProjectDeletionBlocker>,
    /** Whether it keeps documents in S3, which the delete removes unless they are kept. */
    val documentsInS3: Boolean = false,
)
