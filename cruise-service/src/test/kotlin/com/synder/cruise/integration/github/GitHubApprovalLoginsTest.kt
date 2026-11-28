package com.synder.cruise.integration.github

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Who approved is now a decision input, not just a number: a task may not leave Review on bot approvals
 * alone. GitHub returns every review ever left, oldest first, so the reduction below — last review per user
 * wins — is what turns that history into the current verdicts.
 */
class GitHubApprovalLoginsTest {
    @Test
    fun `the last review of each user is the one that counts`() {
        val reviews =
            listOf(
                GitHubReview(state = "CHANGES_REQUESTED", user = "alice"),
                GitHubReview(state = "APPROVED", user = "alice"),
                GitHubReview(state = "APPROVED", user = "review-bot-one"),
            )

        assertThat(GitHubClient.approvedLogins(reviews)).containsExactlyInAnyOrder("alice", "review-bot-one")
    }

    @Test
    fun `an approval a later review dismisses no longer counts`() {
        val reviews =
            listOf(
                GitHubReview(state = "APPROVED", user = "alice"),
                GitHubReview(state = "DISMISSED", user = "alice"),
            )

        assertThat(GitHubClient.approvedLogins(reviews)).isEmpty()
    }

    @Test
    fun `comments do not disturb a standing verdict`() {
        val reviews =
            listOf(
                GitHubReview(state = "APPROVED", user = "alice"),
                GitHubReview(state = "COMMENTED", user = "alice"),
            )

        assertThat(GitHubClient.approvedLogins(reviews)).containsExactly("alice")
    }

    @Test
    fun `changes requested is not an approval`() {
        val reviews = listOf(GitHubReview(state = "CHANGES_REQUESTED", user = "alice"))

        assertThat(GitHubClient.approvedLogins(reviews)).isEmpty()
        assertThat(GitHubClient.changeRequestedLogins(reviews)).containsExactly("alice")
    }
}
