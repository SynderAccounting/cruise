package com.synder.cruise.security.dto

/**
 * A project deleted: gone from the database whatever came after. Its
 * directory was moved aside for removal ([directory]); its documents in its S3 store were listed — how many are queued for
 * deletion ([documentsQueued], null when it has no S3 store or they could not be listed) and why not ([documentsProblem]).
 * Both are removed in the background ([cleanupInBackground]); the platform's log says how that went. No path, bucket or
 * folder is ever answered: the server's log has them.
 */
data class ProjectDeletionResult(
    val projectId: String,
    val name: String,
    val key: String,
    val directory: ProjectDirectoryOutcome,
    val documentsQueued: Int?,
    val documentsProblem: String?,
    val cleanupInBackground: Boolean,
    /** Its documents in S3 were kept, as the delete was asked: nothing was listed or queued there. */
    val documentsKept: Boolean = false,
)
