package com.synder.cruise.security.service

import com.synder.cruise.security.dto.ProjectDeletionCounts
import com.synder.cruise.security.dto.ProjectDeletionResult
import com.synder.cruise.security.dto.ProjectDirectoryOutcome

/** How the audit notes of a deleted project, and of a deleted organization's projects, say what went and what came of it. */
object ProjectDeletionNotes {
    /** What the project held: "3 task(s), 1 bug fix(es), …". */
    fun describe(counts: ProjectDeletionCounts): String =
        "${counts.tasks} task(s), ${counts.bugFixes} bug fix(es), ${counts.repositories} repository(ies), ${counts.agents} agent(s), " +
            "${counts.chats} chat(s), ${counts.snapshots} snapshot(s)"

    /** What became of its directory and its documents in S3 in the request. */
    fun outcome(result: ProjectDeletionResult): String =
        listOf(
            when (result.directory) {
                ProjectDirectoryOutcome.MOVED_ASIDE -> "directory moved aside for removal"
                ProjectDirectoryOutcome.MISSING -> "no directory"
                ProjectDirectoryOutcome.FAILED -> "directory not moved: see the server's log"
            },
            when {
                result.documentsKept -> "documents in S3 kept"
                result.documentsQueued != null -> "${result.documentsQueued} document(s) in S3 queued for deletion"
                result.documentsProblem != null -> result.documentsProblem
                else -> "no S3 store: no documents to delete"
            },
        ).joinToString("; ")
}
