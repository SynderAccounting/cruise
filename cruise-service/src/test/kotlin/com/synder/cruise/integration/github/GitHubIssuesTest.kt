package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The issues API as the GitHub intake reads it (ACME-1460): an issue's fields, pull requests left out, and its name. */
class GitHubIssuesTest {
    private val json = ObjectMapper()

    @Test
    fun `an issue is read with its text, state, address and label names`() {
        val node =
            json.readTree(
                """
                {"number": 123, "title": "Round totals", "body": "Half-up.", "state": "open",
                 "html_url": "https://github.com/acme/core/issues/123", "user": {"login": "ann"},
                 "labels": [{"name": "cruise"}, {"name": "bug"}]}
                """.trimIndent(),
            )

        val issue = GitHubClient.issueOf(node)!!

        assertThat(issue.number).isEqualTo(123)
        assertThat(issue.title).isEqualTo("Round totals")
        assertThat(issue.body).isEqualTo("Half-up.")
        assertThat(issue.open).isTrue()
        assertThat(issue.htmlUrl).isEqualTo("https://github.com/acme/core/issues/123")
        assertThat(issue.labels).containsExactly("cruise", "bug")
        assertThat(issue.user).isEqualTo("ann")
    }

    @Test
    fun `a pull request in the issues listing is no issue, and an issue with no body has none`() {
        val pull = json.readTree("""{"number": 7, "title": "x", "state": "open", "pull_request": {"url": "u"}}""")
        val bare = json.readTree("""{"number": 8, "title": "y", "state": "closed", "body": null, "labels": []}""")

        assertThat(GitHubClient.issueOf(pull)).isNull()
        assertThat(GitHubClient.issueOf(bare)!!.body).isNull()
        assertThat(GitHubClient.issueOf(bare)!!.open).isFalse()
    }

    @Test
    fun `an issue is named org-repo-number, and read back from that or from its address`() {
        val ref = GitHubIssueRef("acme", "core", 123)

        assertThat(ref.toString()).isEqualTo("acme/core#123")
        assertThat(GitHubIssueRef.parse("acme/core#123")).isEqualTo(ref)
        assertThat(GitHubIssueRef.parse("https://github.com/acme/core/issues/123")).isEqualTo(ref)
        assertThat(GitHubIssueRef.parse("https://github.com/acme/core/issues/123#issuecomment-9")).isEqualTo(ref)
        assertThat(GitHubIssueRef.parse("https://github.com/acme/core/pull/123")).isNull()
        assertThat(GitHubIssueRef.parse("#123")).isNull()
        assertThat(GitHubIssueRef.parse("ACME-1502")).isNull()
    }
}
