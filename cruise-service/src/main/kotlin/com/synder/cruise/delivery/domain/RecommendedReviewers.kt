package com.synder.cruise.delivery.domain

/**
 * The reviewers an external agent recommends for a repository's pull request, as it sends them: GitHub logins,
 * comma-separated, typed by another machine. Asked as they arrive, a stray `@`, a login listed twice or a word that
 * is no login at all would make GitHub reject the whole review request.
 */
object RecommendedReviewers {
    /** A GitHub login: letters, digits and single hyphens, never starting with a hyphen, at most 39 characters. */
    private val LOGIN = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")

    /** The logins in [raw], each once (case aside), in the order given; anything that cannot be a login is dropped. */
    fun parse(raw: String?): List<String> =
        raw
            .orEmpty()
            .split(',', ' ', '\t', '\n')
            .map { it.trim().removePrefix("@") }
            .filter { LOGIN.matches(it) }
            .distinctBy { it.lowercase() }

    /** How a list is stored on the repository target: one comma-separated line, or null for nobody. */
    fun format(logins: List<String>): String? = logins.joinToString(", ").ifEmpty { null }
}
