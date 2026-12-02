package com.synder.cruise.skills.service

/**
 * A public GitHub repository skills are installed from, as its address names it: `https://github.com/{owner}/{repo}`,
 * with `.git` at the end or not — no other host, scheme, port, user, path, query or fragment. Strict on purpose: the address
 * is handed to git, and an organization's manager types it.
 */
data class GitHubSkillRepository(
    val owner: String,
    val repo: String,
) {
    /** The address the collection keeps and shows. */
    val address: String get() = "https://github.com/$owner/$repo"

    /** What git clones. */
    val cloneUrl: String get() = "$address.git"

    companion object {
        /**
         * A GitHub owner — letters, digits and single hyphens, no hyphen first or last, 39 characters at most — and a
         * repository name of letters, digits, dots, hyphens and underscores.
         */
        private val ADDRESS =
            Regex("""^https://github\.com/([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)/([A-Za-z0-9._-]{1,100}?)(?:\.git)?$""")

        /** The repository [text] names, surrounding spaces aside; null when it is not such an address. */
        fun parse(text: String): GitHubSkillRepository? {
            val match = ADDRESS.matchEntire(text.trim()) ?: return null
            val (owner, repo) = match.destructured
            if (repo == "." || repo == ".." || repo.equals(".git", ignoreCase = true)) return null
            return GitHubSkillRepository(owner, repo)
        }
    }
}
