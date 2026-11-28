package com.synder.cruise.security

import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.shared.exception.TooManyRequestsException
import org.springframework.stereotype.Component

/**
 * Rate limits of the sign-in endpoints, each counted apart so a flood of one cannot use up another's minute: a script
 * trying addresses at the login form must not stop every signed-in person's token refresh.
 *
 * - A password login counts against the client's address ([PER_ADDRESS]), then the email it tries ([PER_CALLER]), all
 *   logins together under [OVERALL]: one address cannot fill the ceiling, and guesses at one email stop nobody else.
 * - A refresh counts against the user its token names, with no ceiling, since only a holder of a token this portal signed
 *   gets there. An unsigned or expired token names nobody and counts against the address under its own ceiling.
 * - A code exchange counts against the address under its own ceiling; a CLI code also against the person.
 *
 * The address is the one the server sees, behind Cloudflare the edge's: shared by many but unforgeable, hence a budget per
 * address several times a person's. Trust `CF-Connecting-IP` only once the origin takes traffic from Cloudflare alone.
 */
@Component
class SignInLimits(
    private val jwtTokenProvider: JwtTokenProvider,
) {
    private val loginAddresses = KeyedRateLimit(perKey = PER_ADDRESS, overall = OVERALL)
    private val logins = KeyedRateLimit(perKey = PER_CALLER, overall = OVERALL)
    private val refreshes = KeyedRateLimit(perKey = PER_CALLER, overall = Int.MAX_VALUE)
    private val unsignedRefreshes = KeyedRateLimit(perKey = PER_CALLER, overall = OVERALL)
    private val exchanges = KeyedRateLimit(perKey = PER_ADDRESS, overall = OVERALL)
    private val cliCodes = KeyedRateLimit(perKey = PER_CALLER, overall = Int.MAX_VALUE)

    /** The address is counted first, so a refused address uses up no email's minute. */
    fun login(
        email: String,
        clientAddress: String,
    ) {
        count(loginAddresses, clientAddress)
        count(logins, email.trim().lowercase())
    }

    fun refresh(
        refreshToken: String,
        clientAddress: String,
    ) {
        val user = jwtTokenProvider.verifiedSubject(refreshToken)
        if (user != null) count(refreshes, user) else count(unsignedRefreshes, clientAddress)
    }

    fun exchange(clientAddress: String) = count(exchanges, clientAddress)

    fun cliCode(email: String) = count(cliCodes, email.trim().lowercase())

    private fun count(
        limit: KeyedRateLimit,
        key: String,
    ) {
        limit.acquire(key)?.let { throw TooManyRequestsException(it) }
    }

    companion object {
        /** Calls a minute for one person: an email at the login form, a user renewing a token, a person asking for a CLI code. */
        const val PER_CALLER = 10

        /** Calls a minute from one address, which behind a proxy many people share. */
        const val PER_ADDRESS = 60

        /** Calls a minute an endpoint takes from callers nobody vouches for, all together. */
        const val OVERALL = 300
    }
}
