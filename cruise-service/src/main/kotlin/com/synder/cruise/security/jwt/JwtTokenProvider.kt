package com.synder.cruise.security.jwt

import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import java.time.Instant
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

@Component
class JwtTokenProvider(
    @Value("\${jwt.secret}")
    private val jwtSecret: String,
    // 15 min
    @Value("\${jwt.access-token-expiration-ms:900000}")
    private val accessTokenExpirationMs: Long,
    // 7 days
    @Value("\${jwt.refresh-token-expiration-ms:604800000}")
    private val refreshTokenExpirationMs: Long,
) {
    private val key: SecretKey by lazy {
        Keys.hmacShaKeyFor(jwtSecret.toByteArray())
    }

    /**
     * An access token of [email]'s, made at the account's credentials version [credentialsVersion] ([CredentialsVersion]):
     * every token the portal makes carries one. One made at another version than the account's is refused, so a token
     * made with no version given stands only for an account whose credentials never changed.
     */
    fun generateAccessToken(
        email: String,
        credentialsVersion: Int = 0,
    ): String = generateToken(email, credentialsVersion, accessTokenExpirationMs, "access")

    /**
     * A refresh token of [email]'s, made at the account's credentials version [credentialsVersion], as [generateAccessToken]:
     * [grant] its row of the refresh sessions ([com.synder.cruise.security.service.RefreshSessionsService]) — its id (`jti`) and its
     * sign-in's session (`sid`). Without one it is a token no session knows, which a refresh refuses.
     */
    fun generateRefreshToken(
        email: String,
        credentialsVersion: Int = 0,
        grant: RefreshGrant? = null,
    ): String = generateToken(email, credentialsVersion, refreshTokenExpirationMs, "refresh", grant)

    /** How long a refresh token made now stands. */
    fun refreshTokenLifetimeMs(): Long = refreshTokenExpirationMs

    private fun generateToken(
        subject: String,
        credentialsVersion: Int,
        expirationMs: Long,
        type: String,
        grant: RefreshGrant? = null,
    ): String {
        val now = Date()
        val expiry = Date(now.time + expirationMs)
        val builder =
            Jwts
                .builder()
                .subject(subject)
                .claim("type", type)
                .claim(CREDENTIALS_VERSION, credentialsVersion)
                .issuedAt(now)
                .expiration(expiry)
        grant?.let { builder.id(it.id.toString()).claim(SESSION, it.session.toString()) }
        return builder.signWith(key).compact()
    }

    fun getEmailFromToken(token: String): String = getClaims(token).subject

    fun getTokenType(token: String): String = getClaims(token)["type"] as? String ?: "access"

    /** Whom [token] names, when this portal signed it and it has not expired; null for anything else. */
    fun verifiedSubject(token: String): String? = runCatching { getClaims(token).subject }.getOrNull()

    /**
     * When [token] was made, to the second, as the token keeps it (`iat`); null when this portal did not sign it, it has
     * expired, or it says nothing of it.
     */
    fun issuedAt(token: String): Instant? = runCatching { getClaims(token).issuedAt?.toInstant() }.getOrNull()

    /**
     * The account's credentials version [token] was made at ([CredentialsVersion]): 0 for a token that carries none, made
     * before the portal put one in every token; null when this portal did not sign it or it has expired.
     */
    fun credentialsVersion(token: String): Int? = runCatching { (getClaims(token)[CREDENTIALS_VERSION] as? Number)?.toInt() ?: 0 }.getOrNull()

    /**
     * The refresh-session row of a refresh token this portal signed and that has not expired: its id and session, or null for
     * a token that carries neither, and for one this portal did not sign.
     */
    fun refreshGrantOf(token: String): RefreshGrant? =
        runCatching {
            val claims = getClaims(token)
            val id = claims.id ?: return@runCatching null
            val session = claims[SESSION] as? String ?: return@runCatching null
            RefreshGrant(UUID.fromString(id), UUID.fromString(session))
        }.getOrNull()

    fun validateToken(token: String): Boolean =
        try {
            getClaims(token)
            true
        } catch (ex: Exception) {
            logger.debug { "Invalid JWT token: ${ex.message}" }
            false
        }

    private fun getClaims(token: String): Claims =
        Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(token)
            .payload

    companion object {
        /** The claim naming the account's credentials version a token was made at ([CredentialsVersion]). */
        const val CREDENTIALS_VERSION = "cv"

        /** The claim naming the sign-in a refresh token belongs to ([RefreshGrant.session]). */
        const val SESSION = "sid"
    }
}
