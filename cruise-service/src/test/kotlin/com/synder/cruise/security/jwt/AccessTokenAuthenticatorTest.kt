package com.synder.cruise.security.jwt

import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AppUserDetailsService
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import java.util.Date
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

/**
 * What an `Authorization` header's access token authenticates, wherever it is presented: a valid access token of a user
 * who exists and is enabled, and nothing else.
 */
@ExtendWith(MockitoExtension::class)
class AccessTokenAuthenticatorTest {
    @Mock lateinit var userRepository: UserRepository

    private val tokens = JwtTokenProvider(SECRET, 900_000, 604_800_000)

    private val email = "kate@acme.example"

    private fun authenticator() = AccessTokenAuthenticator(tokens, AppUserDetailsService(userRepository))

    private fun user(enabled: Boolean) {
        `when`(userRepository.findByEmail(email))
            .thenReturn(User(email = email, enabled = enabled, roles = mutableSetOf(Role(name = Roles.DEVELOPER))))
    }

    @Test
    fun `an enabled user's access token authenticates them with their roles`() {
        user(enabled = true)

        val authentication = authenticator().authenticate("Bearer ${tokens.generateAccessToken(email)}")

        assertEquals(email, authentication?.name)
        assertTrue(authentication?.isAuthenticated == true)
        assertEquals(listOf("ROLE_DEVELOPER"), authentication?.authorities?.map { it.authority })
    }

    /** A change of credentials ends the tokens made before it: a token stands at the account's version only. */
    @Test
    fun `a token made at an older credentials version authenticates nobody, one made at the account's does`() {
        val before = "Bearer ${tokens.generateAccessToken(email, credentialsVersion = 1)}"
        `when`(userRepository.findByEmail(email)).thenReturn(User(email = email, credentialsVersion = 2))

        assertNull(authenticator().authenticate(before))
        assertNull(authenticator().userOf(before))

        val since = "Bearer ${tokens.generateAccessToken(email, credentialsVersion = 2)}"
        assertEquals(email, authenticator().authenticate(since)?.name)
        assertEquals(email, authenticator().userOf(since)?.username)
    }

    /** Every token made before tokens carried one — the CLI's stored login included — carries no version: it counts as 0. */
    @Test
    fun `a token that carries no version stands while the account's version is 0, and no longer after a change`() {
        val before =
            "Bearer " +
                Jwts
                    .builder()
                    .subject(email)
                    .claim("type", "access")
                    .issuedAt(Date())
                    .expiration(Date(System.currentTimeMillis() + 60_000))
                    .signWith(Keys.hmacShaKeyFor(SECRET.toByteArray()))
                    .compact()
        `when`(userRepository.findByEmail(email)).thenReturn(User(email = email))
        assertEquals(email, authenticator().userOf(before)?.username)

        `when`(userRepository.findByEmail(email)).thenReturn(User(email = email, credentialsVersion = 1))
        assertNull(authenticator().userOf(before))
    }

    @Test
    fun `a disabled user's access token names them but authenticates nobody`() {
        user(enabled = false)
        val authorization = "Bearer ${tokens.generateAccessToken(email)}"

        assertEquals(email, authenticator().emailOf(authorization))
        assertNull(authenticator().authenticate(authorization))
    }

    @Test
    fun `an access token of nobody the portal knows authenticates nobody`() {
        `when`(userRepository.findByEmail(email)).thenReturn(null)

        assertNull(authenticator().authenticate("Bearer ${tokens.generateAccessToken(email)}"))
    }

    @Test
    fun `a refresh token is no access token`() {
        assertNull(authenticator().emailOf("Bearer ${tokens.generateRefreshToken(email)}"))
    }

    @Test
    fun `anything but a bearer access token signed by the portal names nobody`() {
        val foreign = JwtTokenProvider("another-secret-that-is-also-at-least-256-bits-long-for-hs256-padding", 900_000, 604_800_000)

        assertNull(authenticator().emailOf(null))
        assertNull(authenticator().emailOf(tokens.generateAccessToken(email)), "a token without the Bearer scheme")
        assertNull(authenticator().emailOf("Bearer not-a-jwt"))
        assertNull(authenticator().emailOf("Bearer ${foreign.generateAccessToken(email)}"))
    }

    private companion object {
        const val SECRET = "test-jwt-secret-must-be-at-least-256-bits-long-for-hs256-padding-padding"
    }
}
