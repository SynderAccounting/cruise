package com.synder.cruise.integration.github

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * GitHub answers a review request containing the pull request's own author with 422 "Review cannot be
 * requested from pull request author" — and refuses the WHOLE request, so a single bad login means nobody
 * is asked at all. That happened in production once the author stopped being the bot and became the task
 * owner, who is also a configured reviewer. The subtraction below is what prevents it.
 */
class GitHubReviewRequestTest {
    @Test
    fun `the author is dropped from the reviewers`() {
        assertThat(GitHubClient.reviewersMinusAuthor(listOf("alice", "bob"), "bob"))
            .containsExactly("alice")
    }

    @Test
    fun `the author is dropped whatever the case — GitHub logins are case-insensitive`() {
        assertThat(GitHubClient.reviewersMinusAuthor(listOf("Alice", "BOB"), "bob"))
            .containsExactly("Alice")
    }

    @Test
    fun `a hand-typed setting's stray spaces do not hide the author`() {
        assertThat(GitHubClient.reviewersMinusAuthor(listOf(" bob ", "alice"), "bob"))
            .containsExactly("alice")
    }

    @Test
    fun `nothing is left when the author is the only reviewer`() {
        assertThat(GitHubClient.reviewersMinusAuthor(listOf("bob"), "bob")).isEmpty()
    }

    @Test
    fun `a list without the author is untouched, order included`() {
        assertThat(GitHubClient.reviewersMinusAuthor(listOf("alice", "carol"), "bob"))
            .containsExactly("alice", "carol")
    }
}
