package com.synder.cruise.delivery.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Reviewers an agent recommends arrive as free text from another machine. Asked on GitHub as they are, a stray `@`, a
 * login listed twice or a word that is no login at all would make GitHub reject the whole request.
 */
class RecommendedReviewersTest {
    @Test
    fun `logins are split on commas and spaces, stripped of the at sign, and listed once`() {
        assertThat(RecommendedReviewers.parse("@alice, bob  ALICE,carol")).containsExactly("alice", "bob", "carol")
    }

    @Test
    fun `nothing recommended reads as nobody`() {
        assertThat(RecommendedReviewers.parse(null)).isEmpty()
        assertThat(RecommendedReviewers.parse("")).isEmpty()
        assertThat(RecommendedReviewers.parse(" , ")).isEmpty()
    }

    @Test
    fun `a word that cannot be a GitHub login is dropped`() {
        assertThat(RecommendedReviewers.parse("bob, x/y, -dash, ok-login, team@corp")).containsExactly("bob", "ok-login")
    }

    @Test
    fun `stored as one comma-separated line, or not at all`() {
        assertThat(RecommendedReviewers.format(listOf("alice", "bob"))).isEqualTo("alice, bob")
        assertThat(RecommendedReviewers.format(emptyList())).isNull()
    }
}
