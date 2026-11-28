package com.synder.cruise.delivery.domain

/**
 * Who to ask for a review, given what the pull request actually changed.
 *
 * The repositories that hold both halves keep them in packages — `frontend/` and the rest — so a pull request
 * that only touches the frontend has nothing in it for the backend reviewers. Asking them anyway is how a
 * review request turns into noise people learn to ignore, so a frontend-only change asks the frontend
 * reviewers alone.
 *
 * Everything here is deliberately conservative in one direction: when the answer is not knowable — nothing
 * configured, no file list, nobody configured for the frontend — it falls back to the repository's reviewers,
 * which is what the portal did before this existed. Narrowing a review request on a guess would silently drop
 * the people who should have seen the change.
 */
object ReviewerRouting {
    /**
     * Whether [path] belongs to the frontend, per the configured [frontendPaths].
     *
     * An entry without a slash is a folder NAME, matched against whole path segments at any depth — so
     * `frontend` matches `accounting/frontend/src/App.tsx` but neither `frontend-tools/x.ts` nor
     * `docs/frontend.md`. An entry containing a slash is a path prefix, for a frontend that sits somewhere
     * the convention does not cover.
     */
    fun isFrontend(
        path: String,
        frontendPaths: Set<String>,
    ): Boolean {
        val normalisedPath = path.trim().trim('/')
        if (normalisedPath.isEmpty()) return false
        val segments = normalisedPath.split('/')
        return frontendPaths.any { entry ->
            val normalisedEntry = entry.trim().trim('/')
            when {
                normalisedEntry.isEmpty() -> false
                normalisedEntry.contains('/') ->
                    normalisedPath.startsWith("$normalisedEntry/", ignoreCase = true) ||
                        normalisedPath.equals(normalisedEntry, ignoreCase = true)
                // A folder name matches segments only, and never the file itself: `docs/frontend.md` is a
                // document about the frontend, not a change to it.
                else -> segments.dropLast(1).any { it.equals(normalisedEntry, ignoreCase = true) }
            }
        }
    }

    /**
     * The logins to request on a pull request that changed [changedFiles].
     *
     * An empty [changedFiles] means "not known" rather than "changed nothing" — the caller passes what GitHub
     * gave it, and a read that failed gives nothing.
     */
    fun reviewersFor(
        repoReviewers: List<String>,
        frontendReviewers: List<String>,
        changedFiles: List<String>,
        frontendPaths: Set<String>,
    ): List<String> {
        if (frontendPaths.none { it.isNotBlank() } || changedFiles.isEmpty()) return dedup(repoReviewers)
        val frontendFiles = changedFiles.count { isFrontend(it, frontendPaths) }
        return when {
            frontendFiles == 0 -> dedup(repoReviewers)
            // Everything in this pull request is frontend. The repository's reviewers are left out — that is
            // the whole point — unless nobody is configured for the frontend, in which case asking the wrong
            // people still beats asking nobody.
            frontendFiles == changedFiles.size ->
                dedup(frontendReviewers).ifEmpty { dedup(repoReviewers) }
            else -> dedup(repoReviewers + frontendReviewers)
        }
    }

    /** GitHub compares logins case-insensitively, and both lists are hand-typed. First spelling wins. */
    private fun dedup(logins: List<String>): List<String> {
        val seen = linkedMapOf<String, String>()
        logins.forEach { login ->
            val clean = login.trim().removePrefix("@").trim()
            if (clean.isNotEmpty()) seen.putIfAbsent(clean.lowercase(), clean)
        }
        return seen.values.toList()
    }
}
