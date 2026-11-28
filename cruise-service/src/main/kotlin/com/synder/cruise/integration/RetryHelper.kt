package com.synder.cruise.integration

import mu.KotlinLogging
import org.springframework.web.client.RestClientResponseException

private val logger = KotlinLogging.logger {}

object RetryHelper {
    fun <T> withRetry(
        service: String,
        maxAttempts: Int = 3,
        delayMs: Long = 1000,
        retryOn: (Throwable) -> Boolean = ::isWorthRetrying,
        block: () -> T,
    ): T {
        var lastException: Throwable? = null
        // A plain loop, not repeat(): `retryOn` has to be able to STOP the retries. Inside repeat() the only
        // thing it could skip was the log and the sleep, so every failure still burned all attempts.
        for (attempt in 0 until maxAttempts) {
            try {
                return block()
            } catch (e: Throwable) {
                lastException = e
                if (!retryOn(e)) break
                if (attempt < maxAttempts - 1) {
                    logger.warn { "[$service] Attempt ${attempt + 1}/$maxAttempts failed: ${e.message}. Retrying in ${delayMs}ms..." }
                    Thread.sleep(delayMs * (attempt + 1))
                }
            }
        }
        throw lastException!!
    }

    /**
     * Retry only what a second attempt could change.
     *
     * - A **4xx** means the request itself is wrong — a rejected JQL, a project that does not exist, a bad
     *   token. Repeating it only delays the error the caller needs to see; three attempts at 1.5s cost five
     *   seconds before the UI can show it. `408` and `429` are the exceptions: those statuses exist to ask
     *   for a retry.
     * - A bare [IntegrationException] (no cause) is our own validation — a missing setting will not appear
     *   between attempts.
     * - Everything else (5xx, connection resets, timeouts) is worth another go.
     */
    fun isWorthRetrying(error: Throwable): Boolean {
        val status = (error as? RestClientResponseException ?: error.cause as? RestClientResponseException)?.statusCode
        if (status != null && status.is4xxClientError) {
            return status.value() == 408 || status.value() == 429
        }
        return error !is IntegrationException || error.cause != null
    }
}
