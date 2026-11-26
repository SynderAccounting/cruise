package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.tenancy.SeedTenancy
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Auto-resume: when a pause of a Claude subscription ends by itself — at the reset time the CLI gives in epoch seconds, else
 * the retry setting's minutes after it began, and with 0 minutes never: only a manager ends it — and that past that
 * moment it holds nothing.
 */
class ClaudeCreditPausesTest {
    private val now = Instant.parse("2026-10-26T12:00:00Z")
    private val inAnHour = now.plus(Duration.ofMinutes(60))

    @Test
    fun `the reset time the CLI gives in epoch seconds is when the pause ends`() {
        val reset = now.plus(Duration.ofHours(3))

        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${reset.epochSecond}", 60, now)).isEqualTo(reset)
    }

    @Test
    fun `with no reset time the pause ends the retry setting's minutes after it began`() {
        assertThat(ClaudeCreditPauses.resumeAt("Credit balance is too low", 60, now)).isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.resumeAt(null, 90, now)).isEqualTo(now.plus(Duration.ofMinutes(90)))
    }

    @Test
    fun `a reset time written for people, one already past, or one in milliseconds is not read`() {
        assertThat(ClaudeCreditPauses.resumeAt("You've hit your weekly limit · resets 11am (UTC)", 60, now)).isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${now.minusSeconds(60).epochSecond}", 60, now))
            .isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${now.plusSeconds(3600).toEpochMilli()}", 60, now))
            .isEqualTo(inAnHour)
    }

    /** A reset time from the CLI is never more than a week away — no false pause for good. */
    @Test
    fun `a reset time further than a week away is a week away`() {
        val farOff = now.plus(Duration.ofDays(400))

        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${farOff.epochSecond}", 60, now))
            .isEqualTo(now.plus(Duration.ofDays(7)))
    }

    /** A pause of the token that lasted [length] and ended by itself [ago] — or that a manager resumed then, [byManager]. */
    private fun previous(
        length: Duration,
        ago: Duration,
        byManager: Boolean = false,
    ): ClaudeCreditPause {
        val ended = now.minus(ago)
        return ClaudeCreditPause(
            orgId = SeedTenancy.ORG_ID,
            tokenFingerprint = "f00d",
            pausedAt = ended.minus(length),
            resumeAt = if (byManager) ended.plus(Duration.ofMinutes(5)) else ended,
            resumedAt = ended,
            resumedBy = if (byManager) UUID.randomUUID() else null,
        )
    }

    /**
     * Backoff: The limit found again within a day of a pause that ended by itself — it had not reset —
     * gets a pause twice as long as that one, at most a day and never shorter than the setting; anything else, the setting.
     */
    @Test
    fun `a limit found again soon after a pause ended by itself waits twice as long, at most a day`() {
        val hour = Duration.ofMinutes(60)

        assertThat(ClaudeCreditPauses.resumeAt(null, 60, now, previous(hour, Duration.ofMinutes(10)))).isEqualTo(now.plus(Duration.ofMinutes(120)))
        assertThat(ClaudeCreditPauses.resumeAt(null, 60, now, previous(Duration.ofHours(16), Duration.ofMinutes(10))))
            .isEqualTo(now.plus(Duration.ofHours(24)))
        assertThat(ClaudeCreditPauses.resumeAt(null, 60, now, previous(hour, Duration.ofHours(25)))).describedAs("a day ago").isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.resumeAt(null, 60, now, previous(hour, Duration.ofMinutes(10), byManager = true)))
            .describedAs("a manager's resume")
            .isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.resumeAt(null, 1440, now, previous(hour, Duration.ofMinutes(10)))).isEqualTo(now.plus(Duration.ofHours(24)))
        assertThat(ClaudeCreditPauses.resumeAt(null, 0, now, previous(hour, Duration.ofMinutes(10)))).isNull()
        val reset = now.plus(Duration.ofHours(3))
        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${reset.epochSecond}", 60, now, previous(hour, Duration.ofMinutes(10))))
            .describedAs("the CLI's own reset time")
            .isEqualTo(reset)
    }

    @Test
    fun `with 0 minutes no pause ends by itself, a reset time from the CLI included`() {
        assertThat(ClaudeCreditPauses.resumeAt("Credit balance is too low", 0, now)).isNull()
        assertThat(ClaudeCreditPauses.resumeAt("Claude AI usage limit reached|${now.plusSeconds(3600).epochSecond}", 0, now)).isNull()
    }

    @Test
    fun `the pause's sentence says when it resumes by itself, or that only a manager resumes it`() {
        assertThat(ClaudeCreditPauses.sentence("Backend", Instant.parse("2026-10-26T14:02:00Z"))).isEqualTo(
            "Claude's usage limit was reached — Backend's queue is paused; it resumes by itself at Oct 26, 14:02 UTC, " +
                "or a manager can resume it now",
        )
        assertThat(ClaudeCreditPauses.sentence("Backend", null)).isEqualTo(
            "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token",
        )
    }

    /**
     * Claude API key: a key's credit ends as a subscription's limit does — the CLI's reset time, else the retry
     * minutes, backing off —; a rate limit the CLI gave up on the same way; a refused key never by itself.
     */
    @Test
    fun `each kind of pause ends by itself as its kind says`() {
        val hour = Duration.ofMinutes(60)
        val backingOff = previous(hour, Duration.ofMinutes(10))

        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.USAGE_LIMIT, null, 60, now, backingOff)).isEqualTo(now.plus(Duration.ofMinutes(120)))
        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.CREDIT, null, 60, now, backingOff)).isEqualTo(now.plus(Duration.ofMinutes(120)))
        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.RATE_LIMIT, null, 60, now, backingOff)).isEqualTo(now.plus(Duration.ofMinutes(120)))
        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.RATE_LIMIT, null, 60, now)).isEqualTo(inAnHour)
        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.INVALID_KEY, null, 60, now, backingOff)).isNull()
        assertThat(ClaudeCreditPauses.endsAt(ClaudePauseKind.INVALID_TOKEN, "resets|4102444800", 60, now, backingOff)).isNull()
        ClaudePauseKind.entries.forEach { kind ->
            assertThat(ClaudeCreditPauses.endsAt(kind, null, 0, now)).describedAs("$kind with 0 minutes").isNull()
        }
    }

    @Test
    fun `an API key's pause says why, and that a new key ends it`() {
        val credit = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d", kind = ClaudePauseKind.CREDIT)
        val invalid = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d", kind = ClaudePauseKind.INVALID_KEY)
        val limited =
            ClaudeCreditPause(
                orgId = SeedTenancy.ORG_ID,
                tokenFingerprint = "f00d",
                kind = ClaudePauseKind.RATE_LIMIT,
                resumeAt = Instant.parse("2026-10-26T13:00:00Z"),
            )

        assertThat(ClaudeCreditPauses.sentence("Web", credit))
            .isEqualTo("Claude's API key ran out of credit — Web's queue is paused until a manager resumes it or replaces the key")
        assertThat(ClaudeCreditPauses.sentence("Web", invalid))
            .isEqualTo("Claude's API key was refused as invalid — Web's queue is paused until a manager resumes it or replaces the key")
        assertThat(ClaudeCreditPauses.sentence("Web", limited)).isEqualTo(
            "Claude's API key hit its rate limit, or the API was overloaded — Web's queue is paused; it resumes by itself at Oct 26, 13:00 UTC, " +
                "or a manager can resume it now",
        )
        assertThat(ClaudeCreditPauses.sentence("Web", ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d")))
            .describedAs("a subscription's pause, as before")
            .isEqualTo(ClaudeCreditPauses.sentence("Web", null))
    }

    /** A refused subscription token: paused until a manager replaces the token or resumes it, and its run says so. */
    @Test
    fun `a refused subscription token says so, and that a new token ends it`() {
        val refused = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d", kind = ClaudePauseKind.INVALID_TOKEN)

        assertThat(ClaudeCreditPauses.sentence("Web", refused)).isEqualTo(
            "Claude's subscription token was refused as invalid — Web's queue is paused until a manager resumes it or replaces the token",
        )
        assertThat(ClaudeCreditPauses.limitReached(ClaudePauseKind.INVALID_TOKEN))
            .isEqualTo("Claude's subscription token was refused — the task waits for a manager to replace the token.")
        assertThat(ClaudeCreditPauses.limitReached(ClaudePauseKind.USAGE_LIMIT)).isEqualTo(ClaudeCreditPauses.LIMIT_REACHED)
        assertThat(ClaudeCreditPauses.limitReached(null)).isEqualTo(ClaudeCreditPauses.LIMIT_REACHED)
        assertThat(ClaudeCreditPauses.limitReached(ClaudePauseKind.INVALID_KEY)).isEqualTo(ClaudeCreditPauses.API_KEY_LIMIT_REACHED)
    }

    @Test
    fun `a pause holds until it is resumed or its moment comes`() {
        val manual = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d")
        val timed = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d", resumeAt = now)

        assertThat(manual.isOpenAt(now.plus(Duration.ofDays(30)))).isTrue()
        assertThat(timed.isOpenAt(now.minusSeconds(1))).isTrue()
        assertThat(timed.isOpenAt(now)).isFalse()
        manual.resumedAt = now
        assertThat(manual.isOpenAt(now)).isFalse()
    }
}
