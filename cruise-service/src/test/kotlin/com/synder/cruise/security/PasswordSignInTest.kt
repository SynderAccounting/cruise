package com.synder.cruise.security

import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AppUserDetailsService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticationException
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * A password sign-in costs one bcrypt whatever the address typed, and refuses alike an unknown address,
 * a wrong password, an account with no password and a disabled account with a wrong password — no timing and no answer
 * tells one from another. Only the right password learns that an account is disabled.
 */
class PasswordSignInTest {
    /**
     * bcrypt at its lowest cost, counting the hashes it computes to compare: a comparison with no hash to compare to — an
     * account's empty password — answers at once and costs none, which is what a clock would tell apart.
     */
    private class CountingEncoder : PasswordEncoder {
        private val bcrypt = BCryptPasswordEncoder(4)
        var comparisons = 0

        override fun encode(rawPassword: CharSequence?): String? = bcrypt.encode(rawPassword)

        override fun matches(
            rawPassword: CharSequence?,
            encodedPassword: String?,
        ): Boolean {
            if (encodedPassword?.startsWith(BCRYPT) == true) comparisons++
            return bcrypt.matches(rawPassword, encodedPassword)
        }

        private companion object {
            const val BCRYPT = "\$2"
        }
    }

    private val users = mock(UserRepository::class.java)
    private val encoder = CountingEncoder()
    private val signIn = PasswordSignIn(AppUserDetailsService(users), encoder)

    private fun account(
        email: String,
        password: String?,
        enabled: Boolean = true,
    ) {
        `when`(users.findByEmail(email)).thenReturn(User(email = email, password = password?.let(encoder::encode), enabled = enabled))
    }

    /** What signing [email] in with [password] comes to — the refusal's kind, or "signed in" — and how many bcrypt comparisons it took. */
    private fun attempt(
        email: String,
        password: String,
    ): Pair<String, Int> {
        val before = encoder.comparisons
        val outcome =
            try {
                signIn.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(email, password))
                "signed in"
            } catch (e: AuthenticationException) {
                e.javaClass.simpleName
            }
        return outcome to encoder.comparisons - before
    }

    @Test
    fun `an unknown address, a wrong password, no password and a disabled account are refused alike, each after one bcrypt`() {
        account("kate@acme.example", "kate's own password")
        account("google@acme.example", null)
        account("off@acme.example", "off's own password", enabled = false)

        val refusals =
            listOf("nobody@acme.example", "kate@acme.example", "google@acme.example", "off@acme.example").associateWith { attempt(it, "a guess") }

        assertThat(refusals.values).containsOnly("BadCredentialsException" to 1)
    }

    @Test
    fun `only the right password learns that an account is disabled`() {
        account("off@acme.example", "off's own password", enabled = false)

        assertThat(attempt("off@acme.example", "off's own password")).isEqualTo("DisabledException" to 1)
    }

    @Test
    fun `the right password signs an enabled account in, after one bcrypt`() {
        account("kate@acme.example", "kate's own password")

        assertThat(attempt("kate@acme.example", "kate's own password")).isEqualTo("signed in" to 1)
    }
}
