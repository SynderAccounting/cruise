package com.synder.cruise.security.dto

/**
 * What deleting an organization would do, for its dialog: its [members] and each of its [projects] as deleting the project
 * alone would say it; its own directory under the repositories' base; whether any of its projects keeps documents in S3; and
 * what refuses the delete now, by its codes.
 */
data class OrganizationDeletionPreview(
    val organizationId: String,
    val slug: String,
    val name: String,
    val status: String,
    val members: Long,
    val projects: List<ProjectDeletionPreview>,
    val directory: String,
    val documentsInS3: Boolean,
    val blockers: List<ProjectDeletionBlocker>,
)
