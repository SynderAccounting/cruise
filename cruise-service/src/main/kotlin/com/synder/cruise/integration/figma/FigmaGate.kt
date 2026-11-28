package com.synder.cruise.integration.figma

import com.synder.cruise.sources.FigmaPace
import org.springframework.http.HttpHeaders
import org.springframework.web.client.HttpClientErrorException

/**
 * The pace every Tier-1 Figma read passes through.
 *
 * Figma's file, nodes and images endpoints share one budget of 10–20 requests a minute for the whole
 * account, and the portal builds prompts for several tasks at once — so requests are spaced out here
 * rather than fired as phases happen to start. When Figma still answers 429 it names its own price in
 * `Retry-After`; that is worth paying while it is seconds (a minute-window blip), and not worth paying
 * when it is hours (the month's budget is spent, and a phase asleep until tomorrow helps nobody).
 *
 * The [pace] is `sources.figma`'s, read for every request, so an edit holds from the next one. As seeded: one request
 * every six seconds — ten a minute is the smallest Tier-1 budget a paid seat gets — two retries, a wait of at most two
 * minutes (the longest a prompt build is worth delaying for one read), and thirty seconds for a 429 that names no
 * price: long enough for a minute window to roll over.
 */
internal class FigmaGate(
    private val pace: () -> FigmaPace,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    private val lock = Any()
    private var nextSlotAt = 0L

    /** Runs [request] in its turn, waiting out 429s that promise to pass and surfacing ones that do not. */
    fun <T> pass(request: () -> T): T {
        val limits = pace()
        var retries = 0
        while (true) {
            awaitSlot(limits.intervalMs)
            try {
                return request()
            } catch (e: HttpClientErrorException.TooManyRequests) {
                val askedMs =
                    e.responseHeaders
                        ?.getFirst(HttpHeaders.RETRY_AFTER)
                        ?.toLongOrNull()
                        ?.times(1000)
                if (askedMs != null && askedMs > limits.maxRetryWaitMs) {
                    // This lands in the prompt's source note, so it says the one thing worth knowing.
                    throw IllegalStateException(
                        "Figma rate limit (429): asked to retry in ${askedMs / 1000}s — " +
                            "the account's budget is likely spent for a while, not worth a phase waiting on.",
                        e,
                    )
                }
                if (retries >= limits.retries) throw e
                retries++
                sleep(askedMs ?: limits.defaultRetryWaitMs)
            }
        }
    }

    /**
     * Waits for this request's turn. The slot is claimed under the lock but slept on outside it, so a
     * queue of callers stacks their delays without also serialising the requests themselves.
     */
    private fun awaitSlot(intervalMs: Long) {
        val wait: Long
        synchronized(lock) {
            val t = now()
            wait = (nextSlotAt - t).coerceAtLeast(0)
            nextSlotAt = maxOf(t, nextSlotAt) + intervalMs
        }
        if (wait > 0) sleep(wait)
    }
}
