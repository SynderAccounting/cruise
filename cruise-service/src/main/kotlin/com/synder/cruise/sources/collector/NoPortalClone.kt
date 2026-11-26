package com.synder.cruise.sources.collector

/**
 * The archive of a repository the portal keeps no clone of: 409 with [CODE], saying where the agent clones it
 * and at which commit. Not the 404 it was: the repository is in the snapshot, only its code is not kept here.
 */
class NoPortalClone(
    repo: String,
    cloneUrl: String?,
    commit: String,
) : IllegalStateException("Clone ${cloneUrl ?: repo} at $commit — this organization's code isn't kept on Cruise") {
    companion object {
        /** The answer's `code`, for an agent to tell this refusal from any other 409. */
        const val CODE = "NO_PORTAL_CLONE"
    }
}
