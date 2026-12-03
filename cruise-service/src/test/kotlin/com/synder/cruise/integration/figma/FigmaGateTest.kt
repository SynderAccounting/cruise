package com.synder.cruise.integration.figma

import com.synder.cruise.sources.FigmaPace
import com.synder.cruise.sources.canonicalSourceSettings
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException

/**
 * Every Figma read made with one token shares that account's Tier-1 budget of 10–20 requests a minute, so the
 * gate has three jobs: keep the portal's own bursts with a token under that ceiling — a read waiting its turn no
 * longer than its queue's ceiling — keep one token's queue from holding another token's reads, and when Figma still
 * says 429, wait exactly as long as it asked, while that one wait is worth a read's waiting.
 */
class FigmaGateTest {
    private var clock = 0L
    private val sleeps = mutableListOf<Long>()
    private var pace: FigmaPace = canonicalSourceSettings().figma().pace

    /** Callers that all arrive at one instant: a sleep is recorded, and the clock stays where it is. */
    private var frozen = false
    private val gate =
        FigmaGate(pace = { pace }, now = { clock }, sleep = {
            if (!frozen) clock += it
            sleeps += it
        })

    private fun <T> FigmaGate.pass(request: () -> T): T = pass("acme-token", request)

    private fun tooMany(retryAfter: String? = null): HttpClientErrorException {
        val headers = HttpHeaders()
        retryAfter?.let { headers.set(HttpHeaders.RETRY_AFTER, it) }
        return HttpClientErrorException.create(
            HttpStatus.TOO_MANY_REQUESTS,
            "Too Many Requests",
            headers,
            """{"status":429,"err":"Rate limit exceeded"}""".toByteArray(),
            null,
        )
    }

    @Test
    fun `back-to-back requests are spaced apart`() {
        gate.pass { }
        gate.pass { }

        assertThat(sleeps).containsExactly(pace.intervalMs)
    }

    @Test
    fun `the pace is read for every request - a settings edit holds from the next one`() {
        gate.pass { }
        clock += pace.intervalMs
        pace = pace.copy(intervalMs = 1_000)

        gate.pass { }
        gate.pass { }

        assertThat(sleeps).containsExactly(1_000L)
    }

    @Test
    fun `a request after a quiet spell goes straight through`() {
        gate.pass { }
        clock += pace.intervalMs

        gate.pass { }

        assertThat(sleeps).isEmpty()
    }

    /** One organization's reads queue behind each other; another organization's token has a queue of its own. */
    @Test
    fun `a token's queue never holds the reads of another token`() {
        frozen = true
        repeat(3) { gate.pass("acme-token") { } }
        val acmeWaits = sleeps.toList()

        gate.pass("globex-token") { }

        assertThat(acmeWaits).containsExactly(pace.intervalMs, 2 * pace.intervalMs)
        assertThat(sleeps).describedAs("globex waited for nothing").isEqualTo(acmeWaits)
        gate.pass("globex-token") { }
        assertThat(sleeps.last()).describedAs("its own second read keeps its own pace").isEqualTo(pace.intervalMs)
    }

    /** A Figma that is slow to answer one organization holds that organization's reads only. */
    @Test
    fun `a slow answer to one token holds no read of another`() {
        val realGate = FigmaGate(pace = { pace.copy(intervalMs = 60_000) })
        val answering = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow =
            thread {
                realGate.pass("acme-token") {
                    answering.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
        assertThat(answering.await(5, TimeUnit.SECONDS)).isTrue()

        val globex = CompletableFuture.supplyAsync { realGate.pass("globex-token") { "read" } }

        assertThat(globex.get(5, TimeUnit.SECONDS)).isEqualTo("read")
        release.countDown()
        slow.join(5_000)
    }

    /** Thirty prompt builds reading one organization's designs at once, at the pace new organizations get: none fails. */
    @Test
    fun `thirty reads queued with one token at the seeded pace all wait their turn`() {
        frozen = true
        pace = pace.copy(maxQueueWaitMs = SEEDED_QUEUE_WAIT_MS)
        var calls = 0

        repeat(30) { gate.pass { calls++ } }

        assertThat(calls).isEqualTo(30)
        assertThat(sleeps).hasSize(29).endsWith(29 * pace.intervalMs)
    }

    /** The queue ceiling is the turn's alone: a short cap on each 429's wait does not shorten it. */
    @Test
    fun `a read whose turn is further off than the queue ceiling fails at once and takes no turn`() {
        frozen = true
        pace = pace.copy(intervalMs = 60_000, maxQueueWaitMs = 120_000, maxRetryWaitMs = 30_000)
        var calls = 0
        repeat(3) { gate.pass { calls++ } }

        assertThatThrownBy { gate.pass { calls++ } }.hasMessageContaining("180s away").hasMessageContaining("120s")
        assertThatThrownBy { gate.pass { calls++ } }.describedAs("the refused caller took no turn").hasMessageContaining("180s away")

        assertThat(calls).isEqualTo(3)
        assertThat(sleeps).containsExactly(60_000L, 120_000L)
    }

    @Test
    fun `a pace without a queue ceiling lets a read wait its turn however far off it is`() {
        frozen = true
        pace = pace.copy(intervalMs = 600_000, maxQueueWaitMs = null)
        var calls = 0

        repeat(10) { gate.pass { calls++ } }

        assertThat(calls).isEqualTo(10)
        assertThat(sleeps.last()).describedAs("an hour and a half").isEqualTo(5_400_000L)
    }

    @Test
    fun `429 is retried after the wait Figma asked for`() {
        var calls = 0

        val result =
            gate.pass {
                calls++
                if (calls == 1) throw tooMany(retryAfter = "9")
                "ok"
            }

        assertThat(result).isEqualTo("ok")
        assertThat(calls).isEqualTo(2)
        assertThat(sleeps).contains(9_000L)
    }

    @Test
    fun `429 without a Retry-After header is retried after the default wait`() {
        var calls = 0

        gate.pass {
            calls++
            if (calls == 1) throw tooMany()
            "ok"
        }

        assertThat(calls).isEqualTo(2)
        assertThat(sleeps).contains(pace.defaultRetryWaitMs)
    }

    @Test
    fun `429 that keeps coming exhausts the retry budget and surfaces`() {
        var calls = 0

        assertThatThrownBy {
            gate.pass<Unit> {
                calls++
                throw tooMany(retryAfter = "1")
            }
        }.hasMessageContaining("429")

        assertThat(calls).isEqualTo(1 + pace.retries)
    }

    @Test
    fun `a Retry-After longer than a phase can wait fails at once, and says for how long`() {
        var calls = 0

        // A day-long Retry-After means the monthly budget is gone; sleeping on it would hang the phase.
        assertThatThrownBy {
            gate.pass<Unit> {
                calls++
                throw tooMany(retryAfter = "86400")
            }
        }.hasMessageContaining("86400")

        assertThat(calls).isEqualTo(1)
        assertThat(sleeps).isEmpty()
    }

    /** The cap is on each retry's wait: two waits each within it are both waited out, however long they take together. */
    @Test
    fun `each 429 whose wait is within the cap is waited out, retry by retry`() {
        var calls = 0

        val result =
            gate.pass {
                calls++
                when (calls) {
                    1 -> throw tooMany(retryAfter = "${pace.maxRetryWaitMs / 1000}")
                    2 -> throw tooMany(retryAfter = "100")
                    else -> "ok"
                }
            }

        assertThat(result).isEqualTo("ok")
        assertThat(calls).isEqualTo(3)
        assertThat(sleeps).containsExactly(pace.maxRetryWaitMs, 100_000L)
    }

    @Test
    fun `an error that is not a rate limit is not retried`() {
        var calls = 0

        assertThatThrownBy {
            gate.pass<Unit> {
                calls++
                throw IllegalStateException("boom")
            }
        }.hasMessage("boom")

        assertThat(calls).isEqualTo(1)
    }

    private companion object {
        /** How long a read may wait for its turn in its token's queue, as new organizations' settings have it: ten minutes. */
        const val SEEDED_QUEUE_WAIT_MS = 600_000L
    }
}
