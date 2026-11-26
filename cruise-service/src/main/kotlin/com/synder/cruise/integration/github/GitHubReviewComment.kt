package com.synder.cruise.integration.github

data class GitHubReviewComment(
    val id: Long,
    val user: String,
    val body: String,
    val path: String?,
    val createdAt: String,
    /**
     * The first comment of the thread an inline reply belongs to; null for a thread's first comment, for a review
     * summary and for a conversation comment. GitHub takes replies only to a thread's first comment.
     */
    val inReplyToId: Long? = null,
    /**
     * How the author stands to the repository, as GitHub says it (`OWNER`, `MEMBER`, `COLLABORATOR`, `CONTRIBUTOR`, `NONE`…);
     * null where it was not read. A GitHub task's phases take only the first three's comments.
     */
    val authorAssociation: String? = null,
    /**
     * Where GitHub shows the comment. Read for a conversation comment only: it has no path or thread, like a review
     * summary, so its id alone does not say which of the two addresses it has.
     */
    val htmlUrl: String? = null,
)
