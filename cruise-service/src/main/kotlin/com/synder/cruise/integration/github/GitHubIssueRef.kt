package com.synder.cruise.integration.github

/**
 * One GitHub issue named as GitHub names it across repositories — `org/repo#123`. That text is what a task link
 * stores ([toString]), in lower case: GitHub's owner and repository names are case-insensitive, so `Acme/Core#5` and
 * `acme/core#5` are one issue and must be one link. [parse] reads it back, from that form or from an issue's address.
 */
data class GitHubIssueRef(
    val org: String,
    val repo: String,
    val number: Int,
) {
    override fun toString(): String = "${org.lowercase()}/${repo.lowercase()}#$number"

    companion object {
        /** `org/repo#123`, as a whole. */
        private val SHORT = Regex("""^([A-Za-z0-9][A-Za-z0-9-]*)/([A-Za-z0-9._-]+)#(\d+)$""")

        /** An issue's address on any GitHub host: `https://github.com/<org>/<repo>/issues/123`, with whatever follows. */
        private val ADDRESS = Regex("""^https?://[^/\s]+/([A-Za-z0-9][A-Za-z0-9-]*)/([A-Za-z0-9._-]+)/issues/(\d+)(?:[/?#].*)?$""")

        /** [text] as an issue: `org/repo#123` or an issue's address; null for anything else. */
        fun parse(text: String): GitHubIssueRef? {
            val value = text.trim()
            val match = SHORT.matchEntire(value) ?: ADDRESS.matchEntire(value) ?: return null
            val (org, repo, number) = match.destructured
            return number.toIntOrNull()?.let { GitHubIssueRef(org, repo, it) }
        }
    }
}
