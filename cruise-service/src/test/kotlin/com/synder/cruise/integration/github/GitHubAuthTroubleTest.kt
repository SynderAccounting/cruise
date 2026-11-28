package com.synder.cruise.integration.github

import com.synder.cruise.integration.GitHubApiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException

/**
 * Turning GitHub's answers into something an operator can act on.
 *
 * The 404 case is the whole reason this exists: GitHub hides what a token cannot see, so the failure of a
 * pull request that is plainly there reads as "Not Found" and sends people to look for a missing PR instead
 * of a missing permission. The other half is precision — a false positive fails a phase that did nothing
 * wrong, and agent logs are full of the words "403" and "denied" in perfectly healthy runs.
 */
class GitHubAuthTroubleTest {
    private fun apiFailure(status: HttpStatus): GitHubApiException =
        GitHubApiException("getPrReviews failed ($status): {}", HttpClientErrorException(status))

    @Test
    fun `the status is read through the client's own wrapper`() {
        assertEquals(404, GitHubAuthTrouble.statusOf(apiFailure(HttpStatus.NOT_FOUND)))
        assertEquals(403, GitHubAuthTrouble.statusOf(apiFailure(HttpStatus.FORBIDDEN)))
        assertEquals(401, GitHubAuthTrouble.statusOf(apiFailure(HttpStatus.UNAUTHORIZED)))
    }

    /** The connection check's sentence: which of the three it is, GitHub's own words, and where the token is saved. */
    @Test
    fun `a failed connection check says whether the token is dead, blocked, or GitHub silent`() {
        fun refused(
            status: HttpStatus,
            body: String,
        ) = HttpClientErrorException.create(status, status.reasonPhrase, HttpHeaders.EMPTY, body.toByteArray(), null)

        val dead = GitHubAuthTrouble.atConnectionCheck(refused(HttpStatus.UNAUTHORIZED, """{"message": "Bad credentials"}"""))
        val blocked =
            GitHubAuthTrouble.atConnectionCheck(
                refused(HttpStatus.FORBIDDEN, """{"message": "Resource protected by organization SAML enforcement."}"""),
            )
        val silent = GitHubAuthTrouble.atConnectionCheck(java.io.IOException("Connect timed out"))

        assertTrue(
            dead.startsWith("GitHub refused the token (401: Bad credentials): it was revoked, has expired, or was regenerated on GitHub"),
            dead,
        )
        assertTrue(
            dead.endsWith(
                "Fix the portal token (GITHUB_TOKEN) in Organization settings → GitHub, or in the project's settings where it overrides it.",
            ),
            dead,
        )
        assertTrue(blocked.startsWith("GitHub blocked the call (403: Resource protected by organization SAML enforcement.)"), blocked)
        assertEquals("GitHub did not answer: Cruise could not reach it, or it took too long. Test the connection again in a minute.", silent)
    }

    /** A project's token overrides its organization's: the sentence names the one in force, so nobody fixes the other one. */
    @Test
    fun `a failure of the portal's token names where that token is saved`() {
        GitHubAuthTrouble.portalTokenPlace = {
            GitHubAuthTrouble.PortalTokenPlace(
                source = "saved in project Web's settings",
                fix = "in project Web's settings → GitHub, where it overrides Acme's Organization settings",
            )
        }
        try {
            assertEquals(
                "The portal's GitHub token saved in project Web's settings could not finish the GitHub work in api — GitHub said: " +
                    "\"Invalid username or token\". Fix it in project Web's settings → GitHub, where it overrides Acme's Organization settings.",
                GitHubAuthTrouble.explainOutput("Invalid username or token", "api", null),
            )
            assertTrue(GitHubAuthTrouble.fixHint("dev@acme.example").startsWith("dev@acme.example has to fix it in My profile → GitHub tokens"))
        } finally {
            GitHubAuthTrouble.portalTokenPlace = null
        }
        assertTrue(GitHubAuthTrouble.whose(null) == "The portal's own GitHub token", "no place known: the sentence names none")
    }

    @Test
    fun `GitHub's own words are its errors when it lists any, else its message`() {
        fun refused(body: String) =
            GitHubApiException(
                "approvePullRequest failed (422): $body",
                HttpClientErrorException.create(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "Unprocessable Entity",
                    HttpHeaders.EMPTY,
                    body.toByteArray(),
                    null,
                ),
            )

        assertEquals(
            "Can not approve your own pull request",
            GitHubAuthTrouble.answerOf(refused("""{"message":"Unprocessable Entity","errors":["Can not approve your own pull request"]}""")),
        )
        assertEquals("Validation failed", GitHubAuthTrouble.answerOf(refused("""{"message":"x","errors":[{"message":"Validation failed"}]}""")))
        assertEquals("Bad credentials", GitHubAuthTrouble.answerOf(refused("""{"message":"Bad credentials"}""")))
        assertEquals("upstream timed out", GitHubAuthTrouble.answerOf(refused("upstream timed out")))
        assertNull(GitHubAuthTrouble.answerOf(RuntimeException("connection reset")))
    }

    @Test
    fun `a 404 is explained as a token that cannot see the repository, not as a missing pull request`() {
        val message = GitHubAuthTrouble.explain(apiFailure(HttpStatus.NOT_FOUND), "acme-org", "backend", "tim@acme.example")

        assertNotNull(message)
        assertTrue(message!!.contains("tim@acme.example"), "it has to name whose token: $message")
        assertTrue(message.contains("acme-org/backend"), message)
        assertTrue(message.contains("404"), message)
        assertTrue(message.contains("My profile → GitHub tokens"), "and where to fix it: $message")
    }

    @Test
    fun `the portal's own token is named as such when no override was in force`() {
        val message = GitHubAuthTrouble.explain(apiFailure(HttpStatus.NOT_FOUND), "acme-org", "backend", null)

        assertTrue(message!!.contains("portal"), message)
        assertTrue(message.contains("GITHUB_TOKEN"), "the portal token is fixed somewhere else entirely: $message")
    }

    @Test
    fun `a failure that has nothing to do with credentials is not explained away as one`() {
        assertNull(GitHubAuthTrouble.explain(apiFailure(HttpStatus.UNPROCESSABLE_CONTENT), "org", "repo", "dev@acme.example"))
        assertNull(GitHubAuthTrouble.explain(apiFailure(HttpStatus.INTERNAL_SERVER_ERROR), "org", "repo", "dev@acme.example"))
        assertNull(GitHubAuthTrouble.explain(HttpServerErrorException(HttpStatus.BAD_GATEWAY), "org", "repo", null))
        assertNull(GitHubAuthTrouble.explain(RuntimeException("connection reset"), "org", "repo", null))
    }

    @Test
    fun `unambiguous credential refusals are found in git and gh output`() {
        val cases =
            listOf(
                "remote: Permission to acme-org/backend.git denied to devops-dev.",
                "fatal: Authentication failed for 'https://github.com/acme-org/backend.git/'",
                "gh: Resource not accessible by personal access token (HTTP 403)",
                "{\"message\":\"Bad credentials\",\"status\":\"401\"}",
                "remote: Repository not found.",
                "fatal: could not read Username for 'https://github.com': No such device or address",
                "error: The requested URL returned error: 403",
            )
        cases.forEach { line ->
            assertNotNull(GitHubAuthTrouble.inOutput("building...\n$line\ndone"), "should have been caught: $line")
        }
    }

    @Test
    fun `an ordinary session log is not read as a credential failure`() {
        val log =
            """
            Running tests: 403 assertions passed
            The user was denied access by our own permission check in AccessGuard.kt
            gh pr view 7519 --json reviews
            Wrote docs/ACME-1/implement.md
            """.trimIndent()

        assertNull(GitHubAuthTrouble.inOutput(log), "a phase must not fail on the word 403 appearing in its output")
        assertNull(GitHubAuthTrouble.inOutput(""))
    }

    @Test
    fun `code the agent wrote about statuses is not a refusal of its own token`() {
        val log =
            """
            + // Answers HTTP 403 when the caller is not an admin
            + assertEquals("HTTP 404", response.statusText)
            + throw ApiException("HTTP 401 from upstream")
            """.trimIndent()

        assertNull(GitHubAuthTrouble.inOutput(log), "editing a file that mentions a status is not a failure: $log")
        assertNull(GitHubAuthTrouble.notFoundInOutput(log))
    }

    @Test
    fun `a bare Not Found is kept apart from the unambiguous signals`() {
        val log = "gh: Not Found (HTTP 404)"

        assertNull(GitHubAuthTrouble.inOutput(log), "reading something that is not there answers the same way")
        assertNotNull(GitHubAuthTrouble.notFoundInOutput(log), "but a caller that knows better can ask for it")
    }

    @Test
    fun `the output explanation names the repository, the evidence and the owner`() {
        val message = GitHubAuthTrouble.explainOutput("gh: Not Found (HTTP 404)", "backend", "tim@acme.example")

        assertTrue(message.contains("backend"), message)
        assertTrue(message.contains("gh: Not Found"), "the operator gets GitHub's own words: $message")
        assertTrue(message.contains("tim@acme.example"), message)
    }
}
