package com.synder.cruise.integration.github

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The listings whose answer is a COUNT (approvals, change requests, review comments) are wrong rather
 * than merely short when they stop at GitHub's default first page of 30: reviews come back oldest-first
 * and the approvals are always the newest rows, so a busy pull request reports zero approvals and no
 * outstanding change request. These are the two pure pieces of following `Link: rel="next"`.
 */
class GitHubPaginationTest {
    @Test
    fun `next link is the rel-next url`() {
        val header =
            """<https://api.github.com/repos/o/r/pulls/7/reviews?page=2>; rel="next", """ +
                """<https://api.github.com/repos/o/r/pulls/7/reviews?page=5>; rel="last""""
        assertThat(GitHubClient.nextPageLink(header))
            .isEqualTo("https://api.github.com/repos/o/r/pulls/7/reviews?page=2")
    }

    @Test
    fun `next link is null on the last page — prev and first only`() {
        val header =
            """<https://api.github.com/repos/o/r/pulls/7/reviews?page=4>; rel="prev", """ +
                """<https://api.github.com/repos/o/r/pulls/7/reviews?page=1>; rel="first""""
        assertThat(GitHubClient.nextPageLink(header)).isNull()
    }

    @Test
    fun `next link is null when there is no Link header at all`() {
        assertThat(GitHubClient.nextPageLink(null)).isNull()
        assertThat(GitHubClient.nextPageLink("")).isNull()
    }

    /**
     * The header GitHub actually returned for a real pull request. Note the `/repositories/{id}/` form: the
     * next page is NOT the `/repos/{org}/{repo}/` path the first request used, which is why later pages have
     * to be followed as the absolute URI GitHub gives us rather than rebuilt from the original path.
     */
    @Test
    fun `a real GitHub link header yields the next page`() {
        val header =
            """<https://api.github.com/repositories/400000001/pulls/7519/reviews?per_page=3&page=2>; rel="next", """ +
                """<https://api.github.com/repositories/400000001/pulls/7519/reviews?per_page=3&page=3>; rel="last""""
        assertThat(GitHubClient.nextPageLink(header))
            .isEqualTo("https://api.github.com/repositories/400000001/pulls/7519/reviews?per_page=3&page=2")
    }

    /** "nextpage" or a rel that merely contains "next" must not be mistaken for rel="next". */
    @Test
    fun `next link does not match a rel that only looks like next`() {
        val header = """<https://api.github.com/x?page=2>; rel="nextish""""
        assertThat(GitHubClient.nextPageLink(header)).isNull()
    }

    @Test
    fun `per-page is added to a path that has no query string`() {
        assertThat(GitHubClient.withPerPage("/repos/o/r/pulls/7/reviews"))
            .isEqualTo("/repos/o/r/pulls/7/reviews?per_page=100")
    }

    @Test
    fun `per-page is appended to an existing query string`() {
        assertThat(GitHubClient.withPerPage("/repos/o/r/pulls/7/comments?sort=created"))
            .isEqualTo("/repos/o/r/pulls/7/comments?sort=created&per_page=100")
    }

    @Test
    fun `a caller's own per-page is left alone`() {
        val path = "/repos/o/r/pulls?state=open&per_page=50"
        assertThat(GitHubClient.withPerPage(path)).isEqualTo(path)
    }
}
