package com.synder.cruise.integration.figma

import com.synder.cruise.sources.FigmaPace
import com.synder.cruise.sources.canonicalSourceSettings
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException

/**
 * Every Figma read the portal makes shares one Tier-1 budget of 10–20 requests a minute, so the gate has
 * two jobs: keep the portal's own bursts under that ceiling, and when Figma still says 429, wait exactly
 * as long as it asked instead of giving the phase a prompt with no design in it.
 */
class FigmaGateTest {
    private var clock = 0L
    private val sleeps = mutableListOf<Long>()
    private var pace: FigmaPace = canonicalSourceSettings().figma().pace
    private val gate =
        FigmaGate(pace = { pace }, now = { clock }, sleep = {
            clock += it
            sleeps += it
        })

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
}
