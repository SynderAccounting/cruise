package com.synder.cruise.integration.figma

import com.synder.cruise.sources.FigmaPace
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import org.springframework.http.HttpHeaders
import org.springframework.web.client.HttpClientErrorException

/**
 * The pace every Tier-1 Figma read passes through, one queue per token.
 *
 * Figma's file, nodes and images endpoints share one budget of 10–20 requests a minute for the whole
 * account, and the portal builds prompts for several tasks at once — so the reads made with one token are
 * spaced out here rather than fired as phases happen to start. Each token has a queue of its own: the reads of
 * an organization whose Figma is busy or slow never hold another organization's. When Figma still answers 429
 * it names its own price in `Retry-After`; that is worth paying while it is seconds (a minute-window blip), and
 * not worth paying when it is hours (the month's budget is spent, and a phase asleep until tomorrow helps nobody).
 *
 * Two limits, each on a wait of its own. A read waits for its turn in its token's queue no longer than the pace's
 * `maxQueueWaitMs`, when it names one: a read whose turn is further off fails at once and says why — and takes no turn
 * from the reads queued behind it. Each 429's wait is capped by `maxRetryWaitMs`, retry by retry: Figma asking for
 * longer fails the read at once.
 *
 * The [pace] is `sources.figma`'s, read for every request, so an edit holds from the next one. As seeded: one request
 * every six seconds — ten a minute is the smallest Tier-1 budget a paid seat gets — two retries, a wait of at most two
 * minutes for each (the longest a prompt build is worth delaying for one 429), thirty seconds for a 429 that names no
 * price — long enough for a minute window to roll over — and at most ten minutes for a turn: a hundred reads queued.
 */
internal class FigmaGate(
    private val pace: () -> FigmaPace,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /**
     * Each token's queue, filed under a digest of the token: no token is kept here, only one small entry per token the
     * portal has read Figma with.
     */
    private val queues = ConcurrentHashMap<String, Queue>()

    /** Runs [request], made with [token], in that token's turn, waiting out 429s that promise to pass and surfacing ones that do not. */
    fun <T> pass(
        token: String,
        request: () -> T,
    ): T {
        val limits = pace()
        val queue = queues.computeIfAbsent(digest(token)) { Queue() }
        var retries = 0
        while (true) {
            awaitTurn(queue, limits)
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
     * Waits for this request's turn in [queue]. The turn is claimed under the queue's lock but slept on outside it, so a
     * queue of callers stacks their delays without also serialising the requests themselves. A turn further off than the
     * pace's queue ceiling is not claimed: the caller fails at once.
     */
    private fun awaitTurn(
        queue: Queue,
        limits: FigmaPace,
    ) {
        val wait: Long
        synchronized(queue) {
            val t = now()
            wait = (queue.nextSlotAt - t).coerceAtLeast(0)
            val ceiling = limits.maxQueueWaitMs
            if (ceiling != null && wait > ceiling) {
                throw IllegalStateException(
                    "Figma: the next turn for this token is ${wait / 1000}s away — other reads with it are queued ahead, " +
                        "past the ${ceiling / 1000}s a read may wait for its turn.",
                )
            }
            queue.nextSlotAt = maxOf(t, queue.nextSlotAt) + limits.intervalMs
        }
        if (wait > 0) sleep(wait)
    }

    /** One token's queue: when its next request may go. */
    private class Queue {
        var nextSlotAt = 0L
    }

    private fun digest(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
}
