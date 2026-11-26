package com.synder.cruise.security.jwt

import com.synder.cruise.security.service.PortalUserDetails
import java.time.Duration
import java.time.Instant
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Component

/**
 * The rule every way in that takes a user's access token holds it to, the HTTP API and the WebSocket alike: an
 * `Authorization: Bearer` header carrying a valid access token (signed by the portal, unexpired, not a refresh token) of
 * a user who exists and is enabled, made at the credentials version the user is at now ([CredentialsVersion]). A token
 * outlives a change to its user by up to an hour, so the user is read every time instead of being trusted from the token.
 */
@Component
class AccessTokenAuthenticator(
    private val jwtTokenProvider: JwtTokenProvider,
    private val userDetailsService: UserDetailsService,
) {
    /**
     * The user the access token in an [authorization] header names, authenticated with their roles; null when the header
     * holds no valid access token, or its user does not exist or is disabled.
     */
    fun authenticate(authorization: String?): UsernamePasswordAuthenticationToken? {
        val user = userOf(authorization) ?: return null
        return UsernamePasswordAuthenticationToken.authenticated(user, null, user.authorities).apply {
            details = AccessTokenDetails(credentialsVersion = bearer(authorization)?.let(jwtTokenProvider::credentialsVersion))
        }
    }

    /**
     * The user the access token in an [authorization] header names, as long as they exist, are enabled, and the token was
     * made at the credentials version they are at now; null otherwise.
     */
    fun userOf(authorization: String?): UserDetails? {
        val token = bearer(authorization) ?: return null
        val user = emailOf(authorization)?.let(::enabledUser) ?: return null
        return user.takeIf { CredentialsVersion.stands(jwtTokenProvider.credentialsVersion(token), versionOf(it)) }
    }

    /**
     * The user of the access token in [authorization], as [userOf] has them, while the token is younger than [maxAge] — to
     * the second, as a token keeps when it was made; null for an older token too.
     */
    fun freshUserOf(
        authorization: String?,
        maxAge: Duration,
    ): UserDetails? {
        val issuedAt = bearer(authorization)?.let(jwtTokenProvider::issuedAt) ?: return null
        if (Duration.between(issuedAt, Instant.now()) >= maxAge) return null
        return userOf(authorization)
    }

    /**
     * Whether [authentication], made by [authenticate] from an access token, still stands for [user] as the portal has them
     * now: a WebSocket keeps its CONNECT's authentication for as long as the page is open, and a change of the user's
     * credentials since its token was made ends it there too.
     */
    fun stillStands(
        authentication: Authentication,
        user: UserDetails,
    ): Boolean = CredentialsVersion.stands((authentication.details as? AccessTokenDetails)?.credentialsVersion, versionOf(user))

    /**
     * The email the token in an [authorization] header names, as long as it is a valid access token, whoever that user
     * is; null when the header holds no bearer token, or one that is invalid, expired or a refresh token.
     */
    fun emailOf(authorization: String?): String? {
        val token = bearer(authorization) ?: return null
        return if (jwtTokenProvider.validateToken(token) && jwtTokenProvider.getTokenType(token) == "access") {
            jwtTokenProvider.getEmailFromToken(token)
        } else {
            null
        }
    }

    /** The user [email] names, as long as they exist and are enabled. */
    fun enabledUser(email: String): UserDetails? =
        try {
            userDetailsService.loadUserByUsername(email).takeIf { it.isEnabled }
        } catch (e: UsernameNotFoundException) {
            null
        }

    /** The token of an `Authorization: Bearer` header; null for any other header, or none. */
    private fun bearer(authorization: String?): String? = authorization?.takeIf { it.startsWith(BEARER) }?.substring(BEARER.length)

    private fun versionOf(user: UserDetails): Int = (user as? PortalUserDetails)?.credentialsVersion ?: 0

    private companion object {
        const val BEARER = "Bearer "
    }
}
