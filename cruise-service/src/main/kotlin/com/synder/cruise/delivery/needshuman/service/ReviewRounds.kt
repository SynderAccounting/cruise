package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.service.PortalReplies
import com.synder.cruise.integration.github.GitHubReviewComment

/**
 * How many review rounds a pull request has had, counted from its comments: a round is a reviewer's questions and then an
 * answer — Cruise's (a reply carrying [PortalReplies.MARKER]) or one of the account that opened the pull request, the agent
 * that wrote it. Questions in a row, and the answers to them, are one round; questions after an answer open the next one,
 * counted once answered. A notice Cruise posts ([PortalReplies.NOTICE]) and a comment that asks for nothing — a bot's
 * templated verdict — are neither.
 */
object ReviewRounds {
    fun count(
        comments: List<GitHubReviewComment>,
        prAuthor: String?,
        asksNothing: (GitHubReviewComment) -> Boolean,
    ): Int {
        var rounds = 0
        var asked = false
        for (comment in comments.sortedWith(compareBy({ it.createdAt }, { it.id }))) {
            when {
                PortalReplies.NOTICE in comment.body -> Unit
                answers(comment, prAuthor) ->
                    if (asked) {
                        rounds++
                        asked = false
                    }
                !asksNothing(comment) -> asked = true
            }
        }
        return rounds
    }

    private fun answers(
        comment: GitHubReviewComment,
        prAuthor: String?,
    ): Boolean = PortalReplies.MARKER in comment.body || (prAuthor != null && comment.user.equals(prAuthor, ignoreCase = true))
}
