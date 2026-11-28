package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubReviewComment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A session answers review comments on the pull request itself, so its replies come back with the next read of the
 * comments. Taken for a reviewer's, they cost a session that concludes they ask for nothing — and with every person
 * answered, they would have the portal answer itself on every monitor pass.
 */
class PortalRepliesTest {
    private fun comment(
        user: String,
        body: String,
    ) = GitHubReviewComment(id = 1L, user = user, body = body, path = "src/Foo.groovy", createdAt = "2026-10-06T07:00:00Z")

    @Test
    fun `a comment carrying the marker is the portal's own reply, whoever posted it`() {
        val reply = comment("alexey", "Agreed, not pushed: CodeNarc was killed out of memory ${PortalReplies.MARKER}")

        assertThat(PortalReplies.isPortalReply(reply, prAuthor = "CruiseDeveloper")).isTrue()
        assertThat(PortalReplies.isPortalReply(reply, prAuthor = null)).isTrue()
    }

    @Test
    fun `a reply in one of the forms from the pull request's author is the portal's own even without the marker`() {
        PortalReplies.FORMS.forEach { form ->
            assertThat(PortalReplies.isPortalReply(comment("CruiseDeveloper", "${form}something"), prAuthor = "cruisedeveloper"))
                .`as`(form)
                .isTrue()
        }
    }

    @Test
    fun `the same words from anybody else are a reviewer's comment`() {
        assertThat(PortalReplies.isPortalReply(comment("alexey", "Declined: we still need this"), prAuthor = "CruiseDeveloper")).isFalse()
    }

    @Test
    fun `the pull request's author asking for something is a reviewer's comment`() {
        assertThat(PortalReplies.isPortalReply(comment("CruiseDeveloper", "Any feedback?"), prAuthor = "CruiseDeveloper")).isFalse()
    }

    @Test
    fun `with the author unknown only the marker counts`() {
        assertThat(PortalReplies.isPortalReply(comment("CruiseDeveloper", "Fixed in abc1234: renamed"), prAuthor = null)).isFalse()
    }

    // Whether a person's comment got its answer — read from GitHub, not from the session's word.

    private fun c(
        id: Long,
        user: String,
        body: String,
        path: String? = "src/Foo.groovy",
        inReplyTo: Long? = null,
        at: String = "2026-10-06T08:00:00Z",
    ) = GitHubReviewComment(id = id, user = user, body = body, path = path, createdAt = at, inReplyToId = inReplyTo)

    private fun reply(
        id: Long,
        thread: Long,
    ) = c(id, "CruiseDeveloper", "Answer: it stays ${PortalReplies.MARKER}", inReplyTo = thread)

    @Test
    fun `an inline comment answered in its thread owes nothing`() {
        val rename = c(10, "alexey", "rename this")

        assertThat(PortalReplies.unanswered(listOf(rename), listOf(rename, reply(11, thread = 10)), emptyList(), "CruiseDeveloper")).isEmpty()
    }

    /** ACME-18510: "Any feedback?" is a reply of its own; the answer goes to the thread's first comment. */
    @Test
    fun `a follow-up is answered by a reply in its thread after it`() {
        val first = c(10, "alexey", "rename this")
        val followUp = c(12, "alexey", "Any feedback?", inReplyTo = 10)

        assertThat(PortalReplies.unanswered(listOf(followUp), listOf(first, followUp, reply(13, thread = 10)), emptyList(), null)).isEmpty()
    }

    @Test
    fun `a reply that came before the comment does not answer it`() {
        val first = c(10, "alexey", "rename this")
        val followUp = c(12, "alexey", "Any feedback?", inReplyTo = 10)

        assertThat(PortalReplies.unanswered(listOf(followUp), listOf(first, reply(11, thread = 10), followUp), emptyList(), null))
            .containsExactly(followUp)
    }

    @Test
    fun `a reply in another thread does not answer it`() {
        val rename = c(10, "alexey", "rename this")

        assertThat(PortalReplies.unanswered(listOf(rename), listOf(rename, c(20, "bob", "nit"), reply(21, thread = 20)), emptyList(), null))
            .containsExactly(rename)
    }

    @Test
    fun `a reviewer writing in the thread is not the portal's answer`() {
        val rename = c(10, "alexey", "rename this")
        val colleague = c(11, "bob", "+1", inReplyTo = 10)

        assertThat(PortalReplies.unanswered(listOf(rename), listOf(rename, colleague), emptyList(), "CruiseDeveloper")).containsExactly(rename)
    }

    /** A review summary has no thread: the session answers it in the conversation, @-mentioning its author. */
    @Test
    fun `a review summary is answered by a portal comment in the conversation that mentions its author`() {
        val summary = c(30, "alexey", "Please split this method", path = null, at = "2026-10-06T08:00:00Z")
        val answer =
            c(900, "CruiseDeveloper", "@alexey Declined: it is one transaction ${PortalReplies.MARKER}", path = null, at = "2026-10-06T08:05:00Z")
        val toSomebodyElse = c(901, "CruiseDeveloper", "@bob Noted: done ${PortalReplies.MARKER}", path = null, at = "2026-10-06T08:06:00Z")

        assertThat(PortalReplies.unanswered(listOf(summary), listOf(summary), listOf(answer), null)).isEmpty()
        assertThat(PortalReplies.unanswered(listOf(summary), listOf(summary), listOf(toSomebodyElse), null)).containsExactly(summary)
    }

    @Test
    fun `a conversation answer older than the summary does not answer it`() {
        val summary = c(30, "alexey", "Please split this method", path = null, at = "2026-10-06T08:00:00Z")
        val earlier = c(900, "CruiseDeveloper", "@alexey Noted: earlier ${PortalReplies.MARKER}", path = null, at = "2026-10-06T07:00:00Z")

        assertThat(PortalReplies.unanswered(listOf(summary), listOf(summary), listOf(earlier), null)).containsExactly(summary)
    }

    @Test
    fun `a reply's thread is the comment it answers in, a first comment's is its own`() {
        assertThat(PortalReplies.threadOf(c(12, "alexey", "Any feedback?", inReplyTo = 10))).isEqualTo(10L)
        assertThat(PortalReplies.threadOf(c(10, "alexey", "rename"))).isEqualTo(10L)
    }

    @Test
    fun `owed ids are stored comma-separated and read back`() {
        assertThat(PortalReplies.csvOf(listOf(c(10, "a", "x"), c(12, "a", "y"), c(10, "a", "x")))).isEqualTo("10,12")
        assertThat(PortalReplies.idsOf("10,12")).containsExactlyInAnyOrder(10L, 12L)
        assertThat(PortalReplies.idsOf(null)).isEmpty()
        assertThat(PortalReplies.idsOf(" ")).isEmpty()
        assertThat(PortalReplies.csvOf(emptyList())).isNull()
    }

    @Test
    fun `giving up tells the author a person has to answer, as the portal`() {
        val text = PortalReplies.givingUp("alexey")

        assertThat(text).startsWith("@alexey ").contains("this comment", "a person").endsWith(PortalReplies.MARKER)
        assertThat(PortalReplies.isPortalReply(c(1, "CruiseDeveloper", text), null)).isTrue()
    }

    /** In the conversation there is no "this": the give-up on a review summary says which review it means. */
    @Test
    fun `giving up on a review summary links the review`() {
        val text = PortalReplies.givingUp("alexey", link = "https://github.com/o/r/pull/7#pullrequestreview-30")

        assertThat(text).contains("your comment (https://github.com/o/r/pull/7#pullrequestreview-30)")
    }

    @Test
    fun `a mention of somebody whose login starts the same is not a mention of the author`() {
        val summary = c(30, "al", "Please split this method", path = null, at = "2026-10-06T08:00:00Z")
        val toAlice = c(900, "CruiseDeveloper", "@alice Declined: one transaction ${PortalReplies.MARKER}", path = null, at = "2026-10-06T08:05:00Z")

        assertThat(PortalReplies.unanswered(listOf(summary), listOf(summary), listOf(toAlice), null)).containsExactly(summary)
    }

    /** A conversation reply posted before replies carried the marker opens with the @-mention, then the form. */
    @Test
    fun `an unmarked conversation reply from the pull request's author is known by its form after the mention`() {
        val reply = c(900, "CruiseDeveloper", "@alexey Declined: it is one transaction", path = null)

        assertThat(PortalReplies.isPortalReply(reply, prAuthor = "CruiseDeveloper")).isTrue()
    }

    /** GitHub flattens threads to their first comment; were a reply ever to point at a reply, the chain still leads there. */
    @Test
    fun `a reply that points at a reply still belongs to the thread of the first comment`() {
        val first = c(10, "alexey", "rename this")
        val followUp = c(12, "alexey", "Any feedback?", inReplyTo = 10)
        val oddReply = c(13, "CruiseDeveloper", "Answer: renamed ${PortalReplies.MARKER}", inReplyTo = 12)

        assertThat(PortalReplies.unanswered(listOf(followUp), listOf(first, followUp, oddReply), emptyList(), null)).isEmpty()
    }
}
