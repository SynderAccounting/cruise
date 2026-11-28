package com.synder.cruise.delivery.docs

/**
 * Where a task's phase documents live. One document is identified by the task's issue key, the
 * repository it was written for (a two-repo task has two plan.md files, and the card shows both),
 * and its file name from `PhaseDocuments`.
 *
 * A file name may also be a path below the repository's folder — `ACME-2/fix-report.md`, a bug fix's report —
 * with every segment held to the rules of a name. [list] never returns such a document: it
 * answers with the repository's own files, which are its phase documents. [deleteAll] removes it with the task.
 *
 * The store knows nothing about git, worktrees or phases — [PhaseDocumentWorkspace] is what connects
 * it to a working copy. Implementations are storage, and nothing else.
 */
interface PhaseDocumentStore {
    /** False when no storage is configured: callers then fall through to the worktree and the branch. */
    fun enabled(): Boolean

    fun save(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    )

    /**
     * [save], except that the document is never dropped for want of a selected content store: with none selected it
     * goes to the portal's own directory. An external phase's document needs that while no branch exists to carry it
     * — the branch appears at IMPLEMENT — and a GitHub-only setup has nowhere else to keep it.
     */
    fun saveOwnCopy(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) = save(issueKey, repo, fileName, content)

    /**
     * A short name for this store, shown wherever a document's origin is displayed. With several targets
     * configured, "it came from the store" is no longer an answer — the card has to say WHICH one.
     */
    fun sourceName(): String

    /**
     * The document and the name of the store it came from, or null. Overridden by a store that dispatches to
     * others; for a plain store the answer is always its own name.
     */
    fun readWithSource(
        issueKey: String,
        repo: String,
        fileName: String,
    ): Pair<String, String>? = read(issueKey, repo, fileName)?.let { it to sourceName() }

    /** The document, or null when it was never stored. */
    fun read(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String?

    /** The file names stored directly in this task and repository's folder; empty when there are none. */
    fun list(
        issueKey: String,
        repo: String,
    ): List<String>

    fun delete(
        issueKey: String,
        repo: String,
        fileName: String,
    )

    /** Every document of the task, across all repositories — the task itself is gone. */
    fun deleteAll(issueKey: String)

    /**
     * A store Settings no longer selects that can still be reached — S3 taken off the targets with its settings left
     * filled in — or null. Nothing is written there any more, but the documents it holds are not lost: a reader asks it
     * last, after the working copy and the branch, so a copy from before the switch never shadows one written since.
     */
    fun retired(): PhaseDocumentStore? = null
}
