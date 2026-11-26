package com.synder.cruise.security

import com.synder.cruise.shared.exception.TooManyRequestsException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The account endpoints' limits, on a clock of the test's own. */
class SignUpLimitsTest {
    private var now: Instant = Instant.parse("2026-10-27T10:00:00Z")
    private val limits = SignUpLimits { now }

    private fun refused(call: () -> Unit) = assertThatThrownBy { call() }.isInstanceOf(TooManyRequestsException::class.java)

    @Test
    fun `three sign-ups an hour per address, in any case, and the hour frees them`() {
        repeat(3) { limits.signUp("Jordan@Example.com ", "203.0.113.$it") }

        refused { limits.signUp("jordan@example.com", "203.0.113.9") }
        limits.signUp("lena@example.com", "203.0.113.9")
        now = now.plus(Duration.ofMinutes(61))
        limits.signUp("jordan@example.com", "203.0.113.9")
    }

    @Test
    fun `ten sign-ups an hour per client address, whatever the addresses typed`() {
        repeat(10) { limits.signUp("person$it@example.com", "198.51.100.7") }

        refused { limits.signUp("person10@example.com", "198.51.100.7") }
        limits.signUp("person10@example.com", "198.51.100.8")
    }

    @Test
    fun `three new organizations a day per person, and the day frees them`() {
        val person = UUID.randomUUID()
        repeat(3) { limits.createOrganization(person, "203.0.113.$it") }

        refused { limits.createOrganization(person, "203.0.113.9") }
        limits.createOrganization(UUID.randomUUID(), "203.0.113.9")
        now = now.plus(Duration.ofHours(23))
        refused { limits.createOrganization(person, "203.0.113.10") }
        now = now.plus(Duration.ofHours(2))
        limits.createOrganization(person, "203.0.113.10")
    }

    @Test
    fun `five new organizations an hour per client address, twenty an hour in all`() {
        repeat(5) { limits.createOrganization(UUID.randomUUID(), "198.51.100.7") }
        refused { limits.createOrganization(UUID.randomUUID(), "198.51.100.7") }

        repeat(15) { limits.createOrganization(UUID.randomUUID(), "192.0.2.${it / 5}") }
        refused { limits.createOrganization(UUID.randomUUID(), "192.0.2.200") }
        now = now.plus(Duration.ofMinutes(61))
        limits.createOrganization(UUID.randomUUID(), "192.0.2.200")
    }

    @Test
    fun `a hundred sign-ups an hour in all`() {
        repeat(100) { limits.signUp("p$it@example.com", "192.0.2.${it / 10}") }

        refused { limits.signUp("one-more@example.com", "192.0.2.200") }
    }

    @Test
    fun `a new confirmation link once a minute and five times an hour per address`() {
        limits.resend("kate@acme.example")
        refused { limits.resend("KATE@acme.example") }
        repeat(4) {
            now = now.plus(Duration.ofMinutes(1))
            limits.resend("kate@acme.example")
        }
        now = now.plus(Duration.ofMinutes(1))

        refused { limits.resend("kate@acme.example") }
        limits.resend("anna@acme.example")
    }

    @Test
    fun `a reset link once a minute and five times an hour per address, twenty an hour per client`() {
        limits.forgot("kate@acme.example", "203.0.113.1")
        refused { limits.forgot("kate@acme.example", "203.0.113.2") }

        repeat(19) { limits.forgot("person$it@acme.example", "203.0.113.1") }
        refused { limits.forgot("person19@acme.example", "203.0.113.1") }
    }

    /**
     * Every limit has a ceiling for all its keys together, which is what bounds the keys it remembers — a reset
     * link's per-client count had none, and remembered every client that ever asked.
     */
    @Test
    fun `however many addresses and clients call, the limits remember no more keys than their ceilings let through`() {
        repeat(20_000) {
            runCatching { limits.signUp("sign-up-$it@example.com", "client-$it") }
            runCatching { limits.resend("resend-$it@example.com") }
            runCatching { limits.forgot("forgot-$it@example.com", "client-$it") }
            runCatching { limits.submit("client-$it") }
        }

        // A limit remembers at most the keys of the calls it let through: its own ceiling, or the one of the limit before it.
        val ceilings =
            2 * SignUpLimits.SIGN_UPS_OVERALL +
                2 * SignUpLimits.RESENDS_A_MINUTE +
                SignUpLimits.FORGOTS_AN_HOUR + 2 * SignUpLimits.FORGOTS_A_MINUTE +
                SignUpLimits.SUBMITS_A_MINUTE
        assertThat(limits.keysCounted()).isLessThanOrEqualTo(ceilings)
    }

    /** The public card spends nobody's submits, and an answer counts against the person, whatever client sends it. */
    @Test
    fun `an invitation's card counts per client and its answers per person, each on a limit of its own`() {
        val person = UUID.randomUUID()
        repeat(SignUpLimits.CARDS_PER_CLIENT) { limits.invitationCard("203.0.113.4") }
        repeat(SignUpLimits.ANSWERS_PER_PERSON) { limits.invitationAnswer(person) }

        refused { limits.invitationCard("203.0.113.4") }
        refused { limits.invitationAnswer(person) }
        limits.submit("203.0.113.4")
        limits.invitationCard("203.0.113.5")
        limits.invitationAnswer(UUID.randomUUID())
        now = now.plus(Duration.ofMinutes(1))
        limits.invitationCard("203.0.113.4")
        limits.invitationAnswer(person)
    }

    @Test
    fun `a link's token is submitted ten times a minute per client address`() {
        repeat(10) { limits.submit("203.0.113.4") }

        refused { limits.submit("203.0.113.4") }
        limits.submit("203.0.113.5")
        now = now.plus(Duration.ofMinutes(1))
        limits.submit("203.0.113.4")
    }
}
