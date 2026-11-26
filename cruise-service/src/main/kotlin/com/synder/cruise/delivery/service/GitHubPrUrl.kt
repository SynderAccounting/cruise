package com.synder.cruise.delivery.service

/**
 * Parses a GitHub PR URL (`https://github.com/<org>/<repo>/pull/<n>`) into its parts.
 * Matches the URL even when embedded in surrounding text (e.g. a Claude session log line).
 */
object GitHubPrUrl {
    private val RE = Regex("""https://github\.com/([^/\s]+)/([^/\s]+)/pull/(\d+)""")

    fun parse(url: String?): ParsedPrUrl? {
        val match = RE.find(url ?: return null) ?: return null
        val (org, repo, num) = match.destructured
        return ParsedPrUrl(org, repo, num.toIntOrNull() ?: return null)
    }
}
