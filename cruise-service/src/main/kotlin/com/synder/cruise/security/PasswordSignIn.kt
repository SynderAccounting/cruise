package com.synder.cruise.security

import java.security.SecureRandom
import java.util.Base64
import org.springframework.security.authentication.AccountStatusUserDetailsChecker
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * The password sign-in's check: it costs one bcrypt and tells nothing, whatever the address typed.
 * Spring's own provider already compares an unknown address against a password of its own. Here an account with no
 * password — a Google account, or one whose mailed link has not set one yet — is compared against [neverMatching], a bcrypt
 * hash of random bytes made at startup that no password matches, instead of being refused at once; and whether the
 * account is enabled is asked after its password, not before. So a disabled account with a wrong password costs the same
 * bcrypt and gets the same refusal as a wrong password does; only the right password learns that the account is disabled,
 * and even that comes back as the same "Invalid email or password." the sign-in answers to every refusal.
 */
class PasswordSignIn(
    userDetailsService: UserDetailsService,
    passwordEncoder: PasswordEncoder,
) : DaoAuthenticationProvider(userDetailsService) {
    private val neverMatching: String = requireNotNull(passwordEncoder.encode(randomSecret()))

    init {
        setPasswordEncoder(passwordEncoder)
        // Nothing before the password: an account's state is no business of a caller who does not know its password.
        setPreAuthenticationChecks { }
        setPostAuthenticationChecks(AccountStatusUserDetailsChecker())
    }

    override fun additionalAuthenticationChecks(
        userDetails: UserDetails,
        authentication: UsernamePasswordAuthenticationToken,
    ) {
        val compared = if (userDetails.password.isNullOrEmpty()) withNeverMatching(userDetails) else userDetails
        super.additionalAuthenticationChecks(compared, authentication)
    }

    /** [account], which has no password, as it is compared: with [neverMatching] for one. */
    private fun withNeverMatching(account: UserDetails): UserDetails =
        User
            .withUsername(account.username)
            .password(neverMatching)
            .build()

    private companion object {
        const val SECRET_BYTES = 32

        /** A password nobody knows: random bytes, never kept. */
        fun randomSecret(): String = Base64.getEncoder().encodeToString(ByteArray(SECRET_BYTES).also(SecureRandom()::nextBytes))
    }
}
