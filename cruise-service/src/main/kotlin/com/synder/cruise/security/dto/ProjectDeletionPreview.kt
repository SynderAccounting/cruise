package com.synder.cruise.security.dto

/**
 * What deleting a project would do, for its dialog: what it holds, counted; its directory under the
 * repositories' base; and what refuses the delete now, by its codes.
 */
data class ProjectDeletionPreview(
    val projectId: String,
    val key: String,
    val name: String,
    val archived: Boolean,
    val counts: ProjectDeletionCounts,
    val directory: String,
    val blockers: List<ProjectDeletionBlocker>,
)
