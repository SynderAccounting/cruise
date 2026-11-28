package com.synder.cruise.delivery.service

/**
 * Pull-request URLs, parsed in one place.
 *
 * The same regex used to live as a private copy in [PrReviewMonitorService] and [QaCommentReworkService];
 * a third caller is what made the duplication worth removing.
 */
object PrUrls {
    private val NUMBER = Regex("/pull/(\\d+)")
    private val PR_URL = Regex("https://github\\.com/([^/\\s]+)/([^/\\s)\"]+)/pull/(\\d+)")

    /** The pull-request number in a GitHub PR URL, or null when [prUrl] is null or is not one. */
    fun numberOf(prUrl: String?): Int? {
        if (prUrl == null) return null
        return NUMBER
            .find(prUrl)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()
    }

    /**
     * The last pull-request URL in [text] of repository [repo] — the whole name, case-insensitively — or null. A session's
     * log mentions other pull requests too: a sibling repository's, one it read for context. The last of its own repository
     * is the one it opened, which is what IMPLEMENT records.
     */
    fun lastOfRepo(
        text: String?,
        repo: String,
    ): String? =
        PR_URL
            .findAll(text ?: return null)
            .filter { it.groupValues[2].equals(repo, ignoreCase = true) }
            .lastOrNull()
            ?.value
}
