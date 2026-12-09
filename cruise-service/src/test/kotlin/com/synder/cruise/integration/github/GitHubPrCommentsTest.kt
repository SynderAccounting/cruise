package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.sourceSettingsOf
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * What the comment monitors read of a pull request. A person's ask written under it, in its conversation, used to go
 * unseen — only the comments on the code and the reviews' summaries were read (revenue-recognition#1349, ACME-1456).
 */
class GitHubPrCommentsTest {
    /** What each listing of pull request 7 answers, by path; one not here answers an empty list. */
    private val listings = ConcurrentHashMap<String, String>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/repos/acme/web/") { exchange -> exchange.reply(listings[exchange.requestURI.path] ?: "[]") }
            createContext("/users/kate") { exchange -> exchange.reply("""{"login": "Kate", "id": 42, "type": "User"}""") }
            start()
        }

    private fun HttpExchange.reply(body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private val credentials =
        mock(CredentialResolver::class.java).also {
            `when`(it.resolve(IntegrationKeys.GITHUB_TOKEN)).thenReturn("ghp_token")
        }

    private val gitHub =
        GitHubClient(
            credentials,
            ObjectMapper(),
            unguardedHttp(),
            sourceSettingsOf(
                ExampleSources.values +
                    (
                        SourceSettingKeys.GIT to
                            ExampleSources.values
                                .getValue(SourceSettingKeys.GIT)
                                .replace("https://api.github.com", "http://127.0.0.1:${server.address.port}")
                    ),
            ),
        )

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `a comment in the conversation is read with the code's comments and the reviews' summaries, oldest first`() {
        listings["/repos/acme/web/pulls/7/comments"] =
            """[{"id": 20, "user": {"login": "review-bot-two"}, "body": "Check the tenant", "path": "A.kt", "created_at": "2026-11-05T13:29:52Z"}]"""
        listings["/repos/acme/web/pulls/7/reviews"] =
            """
            [{"id": 30, "user": {"login": "review-bot-one"}, "body": "Approve with Comments", "state": "COMMENTED", "submitted_at": "2026-11-04T14:05:21Z"},
             {"id": 31, "user": {"login": "review-bot-two"}, "body": "", "state": "COMMENTED", "submitted_at": "2026-11-05T13:29:52Z"}]
            """.trimIndent()
        listings["/repos/acme/web/issues/7/comments"] =
            """
            [{"id": 40, "user": {"login": "ruslan"}, "body": "The root cause is the Kotlin bump", "created_at": "2026-11-05T14:17:18Z",
              "html_url": "https://github.com/acme/web/pull/7#issuecomment-40"}]
            """.trimIndent()

        val comments = gitHub.getPrReviewComments("acme", "web", 7)

        assertThat(comments.map { it.id }).containsExactly(30L, 20L, 40L)
        val conversation = comments.last()
        assertThat(conversation.user).isEqualTo("ruslan")
        assertThat(conversation.path).isNull()
        assertThat(conversation.htmlUrl).isEqualTo("https://github.com/acme/web/pull/7#issuecomment-40")
    }

    /** A bot posts in the conversation by itself as soon as a pull request opens; that is nobody reviewing. */
    @Test
    fun `a conversation comment alone is no review activity`() {
        listings["/repos/acme/web/issues/7/comments"] =
            """[{"id": 40, "user": {"login": "forge"}, "body": "Best candidate as a reviewer now", "created_at": "2026-11-05T14:17:18Z"}]"""

        assertThat(gitHub.reviewActivity("acme", "web", 7)).isEmpty()
    }

    @Test
    fun `a review and a comment on the code are review activity, each with its author and whether GitHub calls it a bot`() {
        listings["/repos/acme/web/pulls/7/reviews"] =
            """[{"id": 5, "user": {"login": "copilot[bot]", "type": "Bot"}, "body": null, "state": "COMMENTED"}]"""
        listings["/repos/acme/web/pulls/7/comments"] =
            """[{"id": 20, "user": {"login": "kate", "type": "User"}, "body": "Check the tenant", "path": "A.kt", "created_at": "2026-11-05T13:29:52Z"}]"""

        assertThat(gitHub.reviewActivity("acme", "web", 7))
            .containsExactly(GitHubActivity("copilot[bot]", true, ""), GitHubActivity("kate", false, "Check the tenant"))
    }

    @Test
    fun `an account is read by its login, with the numeric id no rename changes`() {
        assertThat(gitHub.accountOf("kate")).isEqualTo(GitHubAccount("Kate", 42, null, null))
    }

    /** The growth guard weighs that count before it asks for the files themselves. */
    @Test
    fun `a pull request read says how many files it changes`() {
        listings["/repos/acme/web/pulls/7"] =
            """
            {"number": 7, "title": "Refund memo", "state": "open", "head": {"ref": "ACME-7-AI"}, "base": {"ref": "main"},
             "user": {"login": "cruise"}, "assignees": [], "merged": false, "merged_at": null, "changed_files": 12}
            """.trimIndent()

        assertThat(gitHub.getPr("acme", "web", 7).changedFiles).isEqualTo(12)
    }
}
