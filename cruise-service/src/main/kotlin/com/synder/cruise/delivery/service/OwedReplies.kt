package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReviewComment

/**
 * The answers the portal owes people on a pull request, read from GitHub — for both comment monitors, the
 * task pull requests' and the QA bug-fix ones'. [PortalReplies] holds the rule; this reads what it needs and posts the
 * give-ups.
 *
 * A person's comment a session was given and left without a reply is owed: the next pass hands it out again, labelled
 * STILL UNANSWERED. If that second session leaves it unanswered too, the portal tells the person on the pull request
 * that a person has to answer. Counted per comment, by whether it was already owed when a session got it — a new
 * comment's first miss is never taken for a second one.
 */
internal object OwedReplies {
    /** What is owed after a session, and what the portal gives up on now. */
    data class Settled(
        val owed: List<GitHubReviewComment>,
        val givingUp: List<GitHubReviewComment>,
    )

    /**
     * After a session that was handed [handed] people's comments, [owedHanded] of them already owed: reads the pull request
     * and settles. Every comment owed before ([owedBefore]) or handed now that still has no portal reply stays owed —
     * except the ones handed already owed, which had their second session and are given up on. A comment gone from the
     * pull request is owed nothing. Null when GitHub cannot be read: the caller keeps what it had, and the comments it
     * handed count as answered, as they always did.
     */
    fun settle(
        gitHubClient: GitHubClient,
        org: String,
        repo: String,
        prNumber: Int,
        owedBefore: Set<Long>,
        handed: List<GitHubReviewComment>,
        owedHanded: Set<Long>,
        prAuthor: String?,
    ): Settled? {
        val candidateIds = owedBefore + handed.map { it.id }
        if (candidateIds.isEmpty()) return Settled(emptyList(), emptyList())
        return try {
            TaskGitHubIdentityService.asPortal {
                val reviewComments = gitHubClient.getPrReviewComments(org, repo, prNumber)
                val candidates = reviewComments.filter { it.id in candidateIds }
                val unanswered = PortalReplies.unanswered(candidates, reviewComments, conversationOf(reviewComments), prAuthor)
                Settled(owed = unanswered.filterNot { it.id in owedHanded }, givingUp = unanswered.filter { it.id in owedHanded })
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * For a monitor pass: the comments among [comments] — the pull request as the pass read it — that [owed] names and no
     * portal reply has answered yet, besides those already in [handedOut]. Writes nothing: what is owed changes only where
     * a session ends, so a pass cannot write an older answer over a newer one.
     */
    fun stillOwed(
        comments: List<GitHubReviewComment>,
        owed: Set<Long>,
        handedOut: List<GitHubReviewComment>,
        prAuthor: String?,
    ): List<GitHubReviewComment> {
        if (owed.isEmpty()) return emptyList()
        val candidates = comments.filter { it.id in owed && handedOut.none { h -> h.id == it.id } }
        if (candidates.isEmpty()) return emptyList()
        return PortalReplies.unanswered(candidates, comments, conversationOf(comments), prAuthor)
    }

    /**
     * Tells each comment's author, where they wrote it, that a person has to answer: in its thread, or — for a review
     * summary or a conversation comment, which have none — in the conversation, linking the comment. Run under the
     * caller's identity (the task's owner). Answers the posts GitHub refused; each is tried once — a POST repeated after
     * a lost answer would post twice.
     */
    fun tellGivingUp(
        gitHubClient: GitHubClient,
        org: String,
        repo: String,
        prNumber: Int,
        comments: List<GitHubReviewComment>,
    ): List<Pair<GitHubReviewComment, Exception>> =
        comments.mapNotNull { comment ->
            try {
                if (comment.path != null) {
                    gitHubClient.replyToReviewComment(org, repo, prNumber, PortalReplies.threadOf(comment), PortalReplies.givingUp(comment.user))
                } else {
                    gitHubClient.commentOnPullRequest(org, repo, prNumber, PortalReplies.givingUp(comment.user, linkTo(org, repo, prNumber, comment)))
                }
                null
            } catch (e: Exception) {
                comment to e
            }
        }

    /** Where [comment] is on GitHub. */
    fun linkTo(
        org: String,
        repo: String,
        prNumber: Int,
        comment: GitHubReviewComment,
    ): String =
        comment.htmlUrl ?: (
            "https://github.com/$org/$repo/pull/$prNumber" +
                if (comment.path != null) "#discussion_r${comment.id}" else "#pullrequestreview-${comment.id}"
        )

    /**
     * The comments with no thread among a pull request's — review summaries and the conversation's: where a portal reply to
     * one of them is posted. Inline comments are answered in their threads.
     */
    private fun conversationOf(comments: List<GitHubReviewComment>): List<GitHubReviewComment> = comments.filter { it.path == null }
}
