package com.synder.cruise.security

import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Calls counted per key, with a ceiling for all keys together. The sign-in endpoints shared one bucket of ten calls a
 * minute across all people, so a dozen token refreshes in the same minute turned somebody away.
 */
class KeyedRateLimitTest {
    private var now: Instant = Instant.parse("2026-10-15T10:00:00Z")

    private fun limit(
        perKey: Int = 3,
        overall: Int = 100,
    ) = KeyedRateLimit(perKey = perKey, overall = overall, window = Duration.ofMinutes(1), now = { now })

    @Test
    fun `each key has a budget of its own`() {
        val limit = limit()
        repeat(3) { assertThat(limit.acquire("kate")).isNull() }

        assertThat(limit.acquire("kate")).isNotNull()
        assertThat(limit.acquire("anna")).isNull()
    }

    @Test
    fun `a refused call says how long until the key's window is over`() {
        val limit = limit()
        repeat(3) { limit.acquire("kate") }
        now = now.plusSeconds(20)

        assertThat(limit.acquire("kate")).isEqualTo(Duration.ofSeconds(40))
    }

    @Test
    fun `the budget is back once the window is over, and refused calls do not push it out`() {
        val limit = limit()
        repeat(3) { limit.acquire("kate") }
        now = now.plusSeconds(59)
        repeat(5) { assertThat(limit.acquire("kate")).isNotNull() }

        now = now.plusSeconds(1)

        assertThat(limit.acquire("kate")).isNull()
    }

    @Test
    fun `calls spread over many keys meet the overall ceiling`() {
        val limit = limit(perKey = 10, overall = 5)
        repeat(5) { assertThat(limit.acquire("caller-$it")).isNull() }
        now = now.plusSeconds(15)

        assertThat(limit.acquire("caller-new")).isEqualTo(Duration.ofSeconds(45))

        now = now.plusSeconds(45)
        assertThat(limit.acquire("caller-new")).isNull()
    }

    @Test
    fun `a call the ceiling refuses does not use its key's budget`() {
        val limit = limit(perKey = 1, overall = 1)
        limit.acquire("kate")

        assertThat(limit.acquire("anna")).isNotNull()

        now = now.plusSeconds(60)
        assertThat(limit.acquire("anna")).isNull()
    }

    @Test
    fun `keys whose window is over are let go, so many callers over time do not grow the map`() {
        val limit = limit(perKey = 10, overall = 1_000)
        repeat(60) { minute ->
            repeat(50) { limit.acquire("caller-$minute-$it") }
            now = now.plusSeconds(60)
        }
        limit.acquire("last")

        assertThat(limit.keysCounted()).isLessThanOrEqualTo(51)
    }
}
