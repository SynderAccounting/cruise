package com.synder.cruise.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException

class RetryHelperTest {
    private fun clientError(status: HttpStatus) = HttpClientErrorException.create(status, status.name, HttpHeaders(), ByteArray(0), null)

    private fun jiraFailure(status: HttpStatus) = JiraApiException("failed ($status)", clientError(status))

    /** Counts attempts so a "retried" claim is measured, not assumed. */
    private fun failWith(
        error: Throwable,
        attempts: MutableList<Int>,
    ): () -> Unit =
        {
            attempts += attempts.size + 1
            throw error
        }

    @Test
    fun `a rejected request is not retried — the request itself is wrong`() {
        val attempts = mutableListOf<Int>()

        assertThrows(JiraApiException::class.java) {
            RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                failWith(jiraFailure(HttpStatus.BAD_REQUEST), attempts)()
            }
        }

        assertEquals(1, attempts.size, "a 400 cannot become a 200 on the next attempt")
    }

    @Test
    fun `a missing resource is not retried`() {
        val attempts = mutableListOf<Int>()

        assertThrows(JiraApiException::class.java) {
            RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                failWith(jiraFailure(HttpStatus.NOT_FOUND), attempts)()
            }
        }

        assertEquals(1, attempts.size)
    }

    @Test
    fun `throttling and request timeout are retried — those ask to be`() {
        for (status in listOf(HttpStatus.TOO_MANY_REQUESTS, HttpStatus.REQUEST_TIMEOUT)) {
            val attempts = mutableListOf<Int>()
            assertThrows(JiraApiException::class.java) {
                RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                    failWith(jiraFailure(status), attempts)()
                }
            }
            assertEquals(3, attempts.size, "$status should be retried")
        }
    }

    @Test
    fun `a server error is retried`() {
        val attempts = mutableListOf<Int>()

        assertThrows(GitHubApiException::class.java) {
            RetryHelper.withRetry("GitHub", maxAttempts = 3, delayMs = 1) {
                failWith(GitHubApiException("boom", clientError(HttpStatus.BAD_GATEWAY)), attempts)()
            }
        }

        assertEquals(3, attempts.size)
    }

    @Test
    fun `a plain network failure is retried`() {
        val attempts = mutableListOf<Int>()

        assertThrows(RuntimeException::class.java) {
            RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                failWith(RuntimeException("connection reset"), attempts)()
            }
        }

        assertEquals(3, attempts.size)
    }

    @Test
    fun `our own validation failure is not retried`() {
        val attempts = mutableListOf<Int>()

        assertThrows(IntegrationException::class.java) {
            RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                failWith(IntegrationException("CredentialResolver", "Settings key 'JIRA_URL' not found"), attempts)()
            }
        }

        assertEquals(1, attempts.size, "a missing setting will not appear between attempts")
    }

    @Test
    fun `a successful call after a retryable failure returns its value`() {
        var calls = 0

        val result =
            RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                calls++
                if (calls == 1) throw RuntimeException("transient") else "ok"
            }

        assertEquals("ok", result)
        assertEquals(2, calls)
    }
}
