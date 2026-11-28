package com.synder.cruise.security

import com.synder.cruise.shared.exception.TooManyRequestsException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * How often the account endpoints answer — the portal's own limits, kept like [SignInLimits]': sign-up, a new
 * confirmation link, a reset link, the submit of a link's token, a new organization, and an invitation's card, accept and
 * decline — limits of their own, so a flood of the public card holds nobody's confirmation or reset. Each counts against the address
 * typed (trimmed, in lower case) — a new organization against the person — and, where the table says so, the client's
 * address — behind Cloudflare the edge's, so coarse, which the per-address and overall ceilings make up for. In memory: a
 * restart starts every count again.
 *
 * Every limit has a ceiling for all its keys together as well as its own per key: only the calls a [KeyedRateLimit] lets
 * through open windows, so its ceiling is what bounds the keys it remembers — a flood of new addresses or clients runs
 * into the ceiling, not into memory. A call is counted by each of its limits in turn and refused by the
 * first that is full; the limits before that one have counted it. A per-client limit comes first, so a client spreading
 * its calls over many addresses spends its own allowance before anybody's. A refusal is a [TooManyRequestsException]
 * (429, `Retry-After`).
 */
@Component
class SignUpLimits(
    now: () -> Instant,
) {
    /** The one Spring uses: the system clock. A test hands the primary constructor a clock of its own. */
    @Autowired
    constructor() : this(Instant::now)

    private val signUpByAddress = KeyedRateLimit(SIGN_UPS_PER_ADDRESS, SIGN_UPS_OVERALL, HOUR, now)
    private val signUpByClient = KeyedRateLimit(SIGN_UPS_PER_CLIENT, SIGN_UPS_OVERALL, HOUR, now)
    private val resendEachMinute = KeyedRateLimit(1, RESENDS_A_MINUTE, MINUTE, now)
    private val resendEachHour = KeyedRateLimit(RESENDS_PER_ADDRESS_AN_HOUR, RESENDS_AN_HOUR, HOUR, now)
    private val forgotEachMinute = KeyedRateLimit(1, FORGOTS_A_MINUTE, MINUTE, now)
    private val forgotEachHour = KeyedRateLimit(FORGOTS_PER_ADDRESS_AN_HOUR, FORGOTS_AN_HOUR, HOUR, now)
    private val forgotByClient = KeyedRateLimit(FORGOTS_PER_CLIENT_AN_HOUR, FORGOTS_AN_HOUR, HOUR, now)
    private val submits = KeyedRateLimit(SUBMITS_PER_CLIENT, SUBMITS_A_MINUTE, MINUTE, now)
    private val organizationsByClient = KeyedRateLimit(ORGANIZATIONS_PER_CLIENT_AN_HOUR, ORGANIZATIONS_AN_HOUR, HOUR, now)
    private val organizationsByPerson = KeyedRateLimit(ORGANIZATIONS_PER_PERSON_A_DAY, ORGANIZATIONS_A_DAY, DAY, now)
    private val invitationCards = KeyedRateLimit(CARDS_PER_CLIENT, CARDS_A_MINUTE, MINUTE, now)
    private val invitationAnswers = KeyedRateLimit(ANSWERS_PER_PERSON, ANSWERS_A_MINUTE, MINUTE, now)
    private val all =
        listOf(
            signUpByAddress,
            signUpByClient,
            resendEachMinute,
            resendEachHour,
            forgotEachMinute,
            forgotEachHour,
            forgotByClient,
            submits,
            organizationsByClient,
            organizationsByPerson,
            invitationCards,
            invitationAnswers,
        )

    /** A sign-up of [email] from [clientAddress]: 10 an hour per client, 3 an hour per address; 100 an hour in all. */
    fun signUp(
        email: String,
        clientAddress: String,
    ) {
        count(signUpByClient, clientAddress)
        count(signUpByAddress, typed(email))
    }

    /** A new confirmation link for [email]: one a minute and 5 an hour per address; 60 a minute and 3,600 an hour in all. */
    fun resend(email: String) {
        count(resendEachMinute, typed(email))
        count(resendEachHour, typed(email))
    }

    /**
     * A reset link for [email] from [clientAddress]: 20 an hour per client, one a minute and 5 an hour per address; 60 a
     * minute and 3,600 an hour in all.
     */
    fun forgot(
        email: String,
        clientAddress: String,
    ) {
        count(forgotByClient, clientAddress)
        count(forgotEachMinute, typed(email))
        count(forgotEachHour, typed(email))
    }

    /** A link's token submitted — to confirm an address or to reset a password — from [clientAddress]: 10 a minute, 300 in all. */
    fun submit(clientAddress: String) = count(submits, clientAddress)

    /**
     * A new organization made by person [userId] from [clientAddress]: 5 an hour per client, 3 a day per person;
     * 20 an hour in all — the platform's brake on new organizations — and a day of that for all the people together.
     */
    fun createOrganization(
        userId: UUID,
        clientAddress: String,
    ) {
        count(organizationsByClient, clientAddress)
        count(organizationsByPerson, userId.toString())
    }

    /** An invitation's card read by its token from [clientAddress] — a public call: 10 a minute per client, 300 in all. */
    fun invitationCard(clientAddress: String) = count(invitationCards, clientAddress)

    /** An invitation accepted or declined by person [userId], signed in: 10 a minute per person, 300 in all. */
    fun invitationAnswer(userId: UUID) = count(invitationAnswers, userId.toString())

    /** How many keys the limits remember now, all of them together: never more than their ceilings let through. */
    internal fun keysCounted(): Int = all.sumOf { it.keysCounted() }

    private fun count(
        limit: KeyedRateLimit,
        key: String,
    ) {
        limit.acquire(key)?.let { throw TooManyRequestsException(it) }
    }

    private fun typed(email: String) = email.trim().lowercase()

    companion object {
        private val MINUTE: Duration = Duration.ofMinutes(1)
        private val HOUR: Duration = Duration.ofHours(1)
        private val DAY: Duration = Duration.ofDays(1)
        const val SIGN_UPS_PER_ADDRESS = 3
        const val SIGN_UPS_PER_CLIENT = 10
        const val SIGN_UPS_OVERALL = 100
        const val RESENDS_PER_ADDRESS_AN_HOUR = 5
        const val RESENDS_A_MINUTE = 60

        /** The hourly limit's ceiling for all addresses together: an hour of [RESENDS_A_MINUTE]. */
        const val RESENDS_AN_HOUR = RESENDS_A_MINUTE * 60
        const val FORGOTS_PER_ADDRESS_AN_HOUR = 5
        const val FORGOTS_PER_CLIENT_AN_HOUR = 20
        const val FORGOTS_A_MINUTE = 60

        /** The hourly limits' ceiling for all clients together, and for all addresses: an hour of [FORGOTS_A_MINUTE]. */
        const val FORGOTS_AN_HOUR = FORGOTS_A_MINUTE * 60
        const val SUBMITS_PER_CLIENT = 10
        const val SUBMITS_A_MINUTE = 300
        const val ORGANIZATIONS_PER_CLIENT_AN_HOUR = 5
        const val ORGANIZATIONS_PER_PERSON_A_DAY = 3
        const val ORGANIZATIONS_AN_HOUR = 20

        /** The daily limit's ceiling for all people together: a day of [ORGANIZATIONS_AN_HOUR]. */
        const val ORGANIZATIONS_A_DAY = ORGANIZATIONS_AN_HOUR * 24
        const val CARDS_PER_CLIENT = 10
        const val CARDS_A_MINUTE = 300
        const val ANSWERS_PER_PERSON = 10
        const val ANSWERS_A_MINUTE = 300
    }
}
