package com.synder.cruise.integration.github

import java.util.Base64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The body of a Contents API write. GitHub needs the blob sha to replace a file and has none to give for a
 * file that is not there yet, so the one thing this must get right is when the sha is sent.
 */
class GitHubContentsPayloadTest {
    @Test
    fun `a file that is not there yet is written without a sha`() {
        val body = GitHubClient.contentsPayload("ACME-1: Implement phase complete", "# Summary", "ACME-1-AI-x", sha = null)

        assertThat(body).doesNotContainKey("sha")
        assertThat(body).containsEntry("message", "ACME-1: Implement phase complete").containsEntry("branch", "ACME-1-AI-x")
    }

    @Test
    fun `replacing a file names the blob it replaces`() {
        assertThat(GitHubClient.contentsPayload("m", "x", "b", sha = "abc123")).containsEntry("sha", "abc123")
    }

    @Test
    fun `the content travels as base64 of its UTF-8 bytes`() {
        val body = GitHubClient.contentsPayload("m", "naïve — café ✓", "b", sha = null)

        assertThat(String(Base64.getDecoder().decode(body.getValue("content")), Charsets.UTF_8)).isEqualTo("naïve — café ✓")
    }
}
