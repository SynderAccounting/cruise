package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.GitHubReviewComment
import org.springframework.stereotype.Service

/**
 * Marks PR review comments as noise BEFORE a session is spawned on them: review bots post templated verdicts
 * ("Final recommendation … APPROVE", quality-gate reports) that ask for nothing, and each would otherwise cost a full
 * session that concludes "non-actionable" and holds the REVIEW→QA move until it ran.
 *
 * Rules come from [DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES] (JSON string array), matched case-insensitively:
 * - `"login"`: silence that author entirely,
 * - `"login: phrase"`: that author's comments containing the phrase,
 * - `"login: phrase1 + phrase2"`: every phrase must appear (order-independent),
 * - login `*` applies the phrases to any author; `"*"` alone would silence everyone and is ignored.
 *
 * The review prompt's own classification stays: this removes only the certain cases.
 */
@Service
class ReviewCommentNoiseFilterService(
    private val deliverySettingsResolver: DeliverySettingsResolver,
) {
    fun isNoise(comment: GitHubReviewComment): Boolean = rules().any { it.matches(comment) }

    private fun rules(): List<Rule> =
        deliverySettingsResolver
            .getList(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, emptyList())
            .mapNotNull { parse(it) }

    private fun parse(entry: String): Rule? {
        val author = entry.substringBefore(':').trim()
        val phrases =
            entry
                .substringAfter(':', missingDelimiterValue = "")
                .split('+')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        if (author.isEmpty()) return null // malformed: no author
        // A wildcard needs at least one phrase: "*" alone would silence every reviewer.
        if (author == WILDCARD && phrases.isEmpty()) return null
        return Rule(author, phrases)
    }

    private data class Rule(
        val author: String,
        val phrases: List<String>,
    ) {
        fun matches(comment: GitHubReviewComment): Boolean {
            if (author != WILDCARD && !comment.user.equals(author, ignoreCase = true)) return false
            return phrases.all { comment.body.contains(it, ignoreCase = true) }
        }
    }

    companion object {
        private const val WILDCARD = "*"
    }
}
