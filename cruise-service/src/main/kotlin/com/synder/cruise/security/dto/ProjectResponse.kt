package com.synder.cruise.security.dto

import java.time.Instant

/**
 * A project as the Projects page lists it. [members] counts the organization's managers, who reach every project, and the
 * people given this one; [tasksInProgress] its tasks not DONE. [createdBy] and [archivedBy] are names (an email when a person
 * has none), null when nobody is known — the projects the migrations made, an account deleted since. [directoryProblem]
 * says why the project's directory is missing; null while it is there.
 */
data class ProjectResponse(
    val id: String,
    val key: String,
    val name: String,
    val createdAt: Instant?,
    val createdBy: String?,
    val archivedAt: Instant?,
    val archivedBy: String?,
    val members: Int,
    val tasksInProgress: Int,
    val status: ProjectStatus,
    val directoryProblem: String?,
    /** Whether the project follows its organization's QA: false once QA was switched off for it. What it means depends on the organization having QA. */
    val qaEnabled: Boolean = true,
)
