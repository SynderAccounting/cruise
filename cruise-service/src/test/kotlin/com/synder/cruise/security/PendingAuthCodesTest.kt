package com.synder.cruise.security

import com.synder.cruise.security.dto.AuthResponse
import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The one-time codes that carry a sign-in's tokens. A browser's code opens only with the nonce in the cookie of the browser
 * that signed in — so a link made from somebody's own fresh code signs no other browser into that account; the Cruise
 * CLI's code opens for the CLI and for no web page. Each lives its own minute, whatever else is issued or redeemed
 * meanwhile, and is spent by the first attempt to redeem it.
 */
class PendingAuthCodesTest {
    private var now: Instant = Instant.parse("2026-10-03T10:00:00Z")
    private val codes = PendingAuthCodes(ttl = Duration.ofSeconds(60), now = { now })
    private val tokens = AuthResponse(accessToken = "access", refreshToken = "refresh")

    @Test
    fun `a browser's code redeems its tokens once, with the nonce of the browser that signed in`() {
        val issued = codes.issue(tokens)

        assertThat(codes.redeem(issued.value, issued.nonce, fromPage = true)).isEqualTo(tokens)
        assertThat(codes.redeem(issued.value, issued.nonce, fromPage = true)).isNull()
    }

    @Test
    fun `a browser's code opens nothing in another browser, and is spent by the attempt`() {
        val victim = codes.issue(tokens)
        val attacker = codes.issue(AuthResponse(accessToken = "attacker", refreshToken = "attacker"))

        // The attacker's link in the victim's browser: the attacker's code, the victim's cookie — or none at all.
        assertThat(codes.redeem(attacker.value, victim.nonce, fromPage = true)).isNull()
        assertThat(codes.redeem(attacker.value, attacker.nonce, fromPage = true)).describedAs("spent by the attempt").isNull()

        val leaked = codes.issue(tokens)
        assertThat(codes.redeem(leaked.value, null, fromPage = true)).isNull()
        assertThat(codes.redeem(leaked.value, null, fromPage = false)).describedAs("nor for a caller that is no page").isNull()
        assertThat(codes.redeem(leaked.value, leaked.nonce, fromPage = true)).describedAs("spent by the attempt").isNull()
    }

    @Test
    fun `the CLI's code redeems its tokens once, for a caller that is not a web page`() {
        val code = codes.issueForCli(tokens)

        assertThat(codes.redeem(code, null, fromPage = false)).isEqualTo(tokens)
        assertThat(codes.redeem(code, null, fromPage = false)).isNull()
    }

    @Test
    fun `the CLI's code opens nothing for a web page, and is spent by the attempt`() {
        val code = codes.issueForCli(tokens)

        assertThat(codes.redeem(code, null, fromPage = true)).isNull()
        assertThat(codes.redeem(code, null, fromPage = false)).describedAs("spent by the attempt").isNull()

        // Nor with a cookie of a sign-in in that browser: a code made for the CLI is not a browser's.
        val other = codes.issueForCli(tokens)
        assertThat(codes.redeem(other, codes.issue(tokens).nonce, fromPage = true)).isNull()
    }

    @Test
    fun `an unknown code redeems nothing`() {
        assertThat(codes.redeem("not-a-code", null, fromPage = false)).isNull()
        assertThat(codes.redeem("not-a-code", "a-nonce", fromPage = true)).isNull()
    }

    @Test
    fun `a code survives other sign-ins until its own minute is up`() {
        val early = codes.issue(tokens)
        val earlyCli = codes.issueForCli(tokens)
        now = now.plusSeconds(59)
        codes.issue(AuthResponse(accessToken = "other", refreshToken = "other"))
        codes.issueForCli(AuthResponse(accessToken = "other", refreshToken = "other"))

        assertThat(codes.redeem(early.value, early.nonce, fromPage = true)).isEqualTo(tokens)
        assertThat(codes.redeem(earlyCli, null, fromPage = false)).isEqualTo(tokens)
    }

    @Test
    fun `a code older than its minute redeems nothing`() {
        val issued = codes.issue(tokens)
        val cli = codes.issueForCli(tokens)
        now = now.plusSeconds(61)

        assertThat(codes.redeem(issued.value, issued.nonce, fromPage = true)).isNull()
        assertThat(codes.redeem(cli, null, fromPage = false)).isNull()
    }

    @Test
    fun `an expired code is dropped when another one is issued`() {
        val stale = codes.issueForCli(tokens)
        now = now.plusSeconds(61)
        codes.issueForCli(tokens)
        now = now.minusSeconds(61)

        assertThat(codes.redeem(stale, null, fromPage = false)).isNull()
    }
}
