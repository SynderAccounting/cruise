package com.synder.cruise.security.dto

/**
 * An organization deleted: gone from the database with everything it cascades, whatever came after. Each of its [projects]
 * as its own delete answered; its own [directory] moved aside for removal. Both are removed in the background
 * ([cleanupInBackground]); the platform's log says how that went.
 */
data class OrganizationDeletionResult(
    val organizationId: String,
    val name: String,
    val slug: String,
    val projects: List<ProjectDeletionResult>,
    val directory: ProjectDirectoryOutcome,
    val cleanupInBackground: Boolean,
)
