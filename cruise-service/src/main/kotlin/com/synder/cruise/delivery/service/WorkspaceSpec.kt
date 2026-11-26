package com.synder.cruise.delivery.service

/** How a session's worktree should be checked out. */
sealed interface WorkspaceSpec {
    /**
     * Check out [branch]; if it doesn't exist, create it from origin/[baseBranch] (or local [baseBranch]).
     * With [fresh], every local trace of [branch] is discarded first — the existing worktree, the
     * local branch and its remote-tracking ref — and the branch is always cut from the base, never
     * from origin/[branch]: a restart must not resurrect the attempt it just threw away.
     */
    data class Branch(
        val branch: String,
        val baseBranch: String,
        val fresh: Boolean = false,
    ) : WorkspaceSpec

    /** Detached checkout at the tip of [ref] — never occupies a branch (bug-fix sessions cut their own). */
    data class DetachedAt(
        val ref: String,
    ) : WorkspaceSpec
}
