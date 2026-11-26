package com.synder.cruise.delivery.docs

/**
 * The order every reader of a phase document uses: the store, then the session worktree, then the
 * branch. Kept in one object so "where did this document come from" has a single answer, and so the
 * order can be tested without a service that needs twenty collaborators to construct.
 */
object PhaseDocumentSources {
    data class Resolved(
        val content: String,
        val source: String,
    )

    /**
     * [fromStore] is the document and the name of the store that had it — the store is a router over several
     * targets now, so "it came from the store" is not a source a reader can act on. [fromDisk] is the session's
     * own working copy, which is transient and deliberately named apart from the portal's durable disk store.
     */
    fun resolve(
        fromStore: Pair<String, String>?,
        fromDisk: String?,
        fromBranch: String?,
    ): Resolved? =
        when {
            fromStore != null -> Resolved(fromStore.first, fromStore.second)
            fromDisk != null -> Resolved(fromDisk, "worktree")
            fromBranch != null -> Resolved(fromBranch, "github")
            else -> null
        }
}
