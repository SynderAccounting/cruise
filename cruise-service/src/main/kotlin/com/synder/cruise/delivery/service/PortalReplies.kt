package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubReviewComment

/**
 * The replies a session posts on a pull request, and how the monitors tell them from what reviewers write.
 *
 * A session answers on the pull request itself, as the account it works under, so its inline replies come back with
 * the next read of the review comments looking like anybody else's. They used to reach the next session as new comments
 * ("CruiseDeveloper (human)"), which spent a whole session concluding they asked for nothing; with every person now
 * answered, the same reading would have the portal answer itself on every monitor pass.
 *
 * So every reply ends with [MARKER], an HTML comment GitHub does not render. A reply without it — posted before the
 * marker existed, or by a session that left it out — is still known by its form when it comes from the pull request's
 * author: the account the portal opened the pull request with.
 */
object PortalReplies {
    /** Ends every reply a session posts. Invisible on GitHub. */
    const val MARKER = "<!-- cruise-portal-reply -->"

    /** Ends a notice Cruise itself posts on a pull request — not a reply to anyone, and asking for nothing. Invisible on GitHub. */
    const val NOTICE = "<!-- cruise-portal-notice -->"

    /** How a reply begins: the forms the review prompts allow, which list every one of them. */
    val FORMS = listOf("Fixed in ", "Agreed, not pushed:", "Declined:", "Out of scope of ", "Not reproducible:", "Answer:", "Noted:")

    /** Whether [comment] is one of the portal's own replies, on a pull request opened by [prAuthor] (null when unknown). */
    fun isPortalReply(
        comment: GitHubReviewComment,
        prAuthor: String?,
    ): Boolean =
        MARKER in comment.body ||
            NOTICE in comment.body ||
            (
                prAuthor != null &&
                    comment.user.equals(prAuthor, ignoreCase = true) &&
                    // A reply in the conversation opens with the @-mention of whoever it answers, then the form.
                    comment.body
                        .trimStart()
                        .replaceFirst(LEADING_MENTION, "")
                        .let { body -> FORMS.any { body.startsWith(it) } }
            )

    /** The thread an inline comment belongs to — its first comment, the only one GitHub takes a reply to. */
    fun threadOf(comment: GitHubReviewComment): Long = comment.inReplyToId ?: comment.id

    /**
     * The comments in [handed] that no portal reply answered: none came after an inline one in its thread, and none came
     * in the conversation, @-mentioning its author, no earlier than a review summary or a conversation comment, which have
     * no thread of their own. [reviewComments] are the pull request's comments as read now; [conversation] the ones with no
     * thread, where those two are answered. A session's own account of what it answered is not asked: in one incident it put
     * its reply off.
     */
    fun unanswered(
        handed: List<GitHubReviewComment>,
        reviewComments: List<GitHubReviewComment>,
        conversation: List<GitHubReviewComment>,
        prAuthor: String?,
    ): List<GitHubReviewComment> {
        val byId = reviewComments.associateBy { it.id }

        // GitHub flattens a thread to its first comment; were a reply ever to point at a reply, the chain still leads there.
        fun root(comment: GitHubReviewComment): Long {
            var current = comment
            repeat(byId.size) { current = byId[current.inReplyToId ?: return current.id] ?: return threadOf(current) }
            return threadOf(current)
        }
        return handed.filterNot { comment ->
            if (comment.path != null) {
                val thread = root(comment)
                reviewComments.any { it.path != null && it.id > comment.id && root(it) == thread && isPortalReply(it, prAuthor) }
            } else {
                // One reply answers every earlier summary of the same person: the conversation has no threads to tell them apart.
                val mention = Regex("@${Regex.escape(comment.user)}(?![A-Za-z0-9-])", RegexOption.IGNORE_CASE)
                conversation.any { it.createdAt >= comment.createdAt && isPortalReply(it, prAuthor) && mention.containsMatchIn(it.body) }
            }
        }
    }

    /** The ids of the comments a person is still owed an answer on, as stored: comma-separated. */
    fun idsOf(csv: String?): Set<Long> =
        csv
            ?.split(',')
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.toSet()
            .orEmpty()

    fun csvOf(comments: Collection<GitHubReviewComment>): String? = csvOfIds(comments.map { it.id })

    fun csvOfIds(ids: Collection<Long>): String? = ids.distinct().joinToString(",").ifEmpty { null }

    /**
     * What the portal posts on a person's comment two sessions left unanswered: no answer is coming from Cruise, so a
     * person has to give one. In the conversation there is no "this", so the [link] of a review summary or a conversation
     * comment says which one it means. It carries the marker like every reply, so no session answers it — and it settles
     * what was owed.
     */
    fun givingUp(
        author: String,
        link: String? = null,
    ): String {
        val what = if (link == null) "this comment" else "your comment ($link)"
        return "@$author Cruise could not answer $what — it is left for a person to answer.\n\n$MARKER"
    }

    private val LEADING_MENTION = Regex("^@[A-Za-z0-9-]+\\s+")
}
