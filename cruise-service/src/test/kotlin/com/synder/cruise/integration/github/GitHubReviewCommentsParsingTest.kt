package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the portal reads to tell whether a person's comment got its reply. A follow-up in a thread is a comment of its own,
 * and GitHub replies only to a thread's first comment — so an inline comment has to carry which thread it belongs to.
 */
class GitHubReviewCommentsParsingTest {
    private val mapper = ObjectMapper()

    @Test
    fun `an inline reply carries the first comment of its thread`() {
        val comment =
            GitHubClient.inlineCommentOf(
                mapper.readTree(
                    """{"id":12,"in_reply_to_id":10,"user":{"login":"alexey"},"body":"Any feedback?","path":"A.groovy","created_at":"2026-10-06T08:00:00Z"}""",
                ),
            )

        assertThat(comment.inReplyToId).isEqualTo(10L)
        assertThat(comment.path).isEqualTo("A.groovy")
        assertThat(comment.user).isEqualTo("alexey")
    }

    @Test
    fun `a thread's first comment has no thread above it`() {
        val comment =
            GitHubClient.inlineCommentOf(
                mapper.readTree(
                    """{"id":10,"in_reply_to_id":null,"user":{"login":"alexey"},"body":"rename","path":"A.groovy","created_at":"2026-10-06T07:00:00Z"}""",
                ),
            )

        assertThat(comment.inReplyToId).isNull()
    }

    @Test
    fun `a conversation comment has no file and no thread`() {
        val comment =
            GitHubClient.conversationCommentOf(
                mapper.readTree(
                    """{"id":99,"user":{"login":"CruiseDeveloper"},"body":"@alexey Answer: yes","created_at":"2026-10-06T09:00:00Z"}""",
                ),
            )

        assertThat(comment.id).isEqualTo(99L)
        assertThat(comment.path).isNull()
        assertThat(comment.inReplyToId).isNull()
        assertThat(comment.createdAt).isEqualTo("2026-10-06T09:00:00Z")
        assertThat(comment.body).isEqualTo("@alexey Answer: yes")
    }
}
