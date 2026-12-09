package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.needshuman.service.ReviewRounds
import com.synder.cruise.delivery.service.PortalReplies
import com.synder.cruise.integration.github.GitHubReviewComment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A round is a reviewer's questions, then the answer of Cruise or of the pull request's author: counted once answered. */
class ReviewRoundsTest {
    private var id = 0L

    private fun comment(
        user: String,
        body: String,
        at: String,
    ) = GitHubReviewComment(id = ++id, user = user, body = body, path = null, createdAt = at)

    private val verdict = { c: GitHubReviewComment -> c.body.startsWith("Final recommendation") }

    @Test
    fun `questions in a row and the answers to them are one round, and the next questions open the next`() {
        val comments =
            listOf(
                comment("bot-a", "Add retries to the request", "2026-12-08T10:00:00Z"),
                comment("bot-b", "Extract an HTTP client", "2026-12-08T10:01:00Z"),
                comment("cruise-dev", "Fixed in abc123: retries added\n${PortalReplies.MARKER}", "2026-12-08T10:20:00Z"),
                comment("cruise-dev", "Declined: one client is enough\n${PortalReplies.MARKER}", "2026-12-08T10:20:05Z"),
                comment("kate", "Why no test for the retry?", "2026-12-08T11:00:00Z"),
                comment("forge-bot", "Answer: covered by RetryTest", "2026-12-08T11:30:00Z"),
            )

        assertThat(ReviewRounds.count(comments, prAuthor = "forge-bot", asksNothing = verdict)).isEqualTo(2)
    }

    @Test
    fun `questions nobody answered yet, a bot's verdict and Cruise's own notice open no round`() {
        val comments =
            listOf(
                comment("bot-a", "Final recommendation: APPROVE", "2026-12-08T10:00:00Z"),
                comment("cruise-dev", "Noted: nothing to change\n${PortalReplies.MARKER}", "2026-12-08T10:05:00Z"),
                comment("portal", "Review round limit reached (10 of 10)\n${PortalReplies.NOTICE}", "2026-12-08T10:06:00Z"),
                comment("kate", "Rename the memo field", "2026-12-08T10:10:00Z"),
            )

        assertThat(ReviewRounds.count(comments, prAuthor = "forge-bot", asksNothing = verdict)).isZero()
    }

    @Test
    fun `comments are taken in the order they were written, whatever order GitHub lists them in`() {
        val question = comment("bot-a", "Add retries", "2026-12-08T10:00:00Z")
        val answer = comment("forge-bot", "Fixed in abc123: retries", "2026-12-08T10:30:00Z")

        assertThat(ReviewRounds.count(listOf(answer, question), prAuthor = "Forge-Bot", asksNothing = verdict)).isEqualTo(1)
    }
}
