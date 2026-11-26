package com.synder.cruise.security.service

import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.UserEmailToken
import com.synder.cruise.security.repository.UserEmailTokenRepository
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * The one-time tokens of the links the portal mails: confirming an address and resetting a password. A
 * token is 32 random bytes; the link carries them base64url-encoded and the database only their SHA-256 ([hashOf]). A token
 * is spent once ([spend]); a spent or expired one stays until the daily sweep ([sweep]) deletes it a week after it expired.
 */
@Component
class EmailTokens(
    private val tokens: UserEmailTokenRepository,
) {
    private val random = SecureRandom()

    /** A new token of [purpose] for account [userId], sent to [email]; with [spendOlder], the account's open ones of it are spent first. */
    @Transactional
    fun issue(
        userId: UUID,
        email: String,
        purpose: EmailTokenPurpose,
        spendOlder: Boolean = false,
    ): IssuedEmailToken {
        val now = Instant.now()
        if (spendOlder) tokens.spendOpen(userId, purpose, now)
        val token = newToken(random)
        val expiresAt = now.plus(purpose.lifetime)
        tokens.save(UserEmailToken(userId = userId, purpose = purpose, tokenHash = hashOf(token)!!, email = email, expiresAt = expiresAt))
        return IssuedEmailToken(token, expiresAt)
    }

    /** What [token], as a link carried it, is for [purpose] now. */
    @Transactional(readOnly = true)
    fun lookup(
        token: String,
        purpose: EmailTokenPurpose,
    ): EmailTokenLookup {
        val found = hashOf(token)?.let(tokens::findByTokenHash)?.takeIf { it.purpose == purpose } ?: return EmailTokenLookup.Unknown
        return if (isOpen(found, Instant.now())) EmailTokenLookup.Open(found) else EmailTokenLookup.Closed(found)
    }

    /** Spends [token]: true for the one call that spent it, false when another request spent it first. */
    @Transactional
    fun spend(token: UserEmailToken): Boolean = tokens.spend(token.id!!, Instant.now()) == 1

    /** Spends every open token of [purpose] of account [userId]. */
    @Transactional
    fun spendOpen(
        userId: UUID,
        purpose: EmailTokenPurpose,
    ) {
        tokens.spendOpen(userId, purpose, Instant.now())
    }

    /** Deletes the tokens that expired more than [KEPT_AFTER_EXPIRY] before [now]; answers how many it deleted. */
    @Transactional
    fun sweep(now: Instant = Instant.now()): Int = tokens.deleteExpiredBefore(now.minus(KEPT_AFTER_EXPIRY))

    companion object {
        /** How long a spent or expired token stays after it expired, before the sweep deletes it. */
        val KEPT_AFTER_EXPIRY: Duration = Duration.ofDays(7)

        private const val TOKEN_BYTES = 32

        /** A new token: [TOKEN_BYTES] random bytes, base64url without padding — 43 characters a link carries as they are. */
        fun newToken(random: SecureRandom): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

        /** What the database keeps of [token]: the SHA-256 of its bytes in hex; null for anything that is no token of the portal's. */
        fun hashOf(token: String): String? {
            val bytes =
                try {
                    Base64.getUrlDecoder().decode(token.trim())
                } catch (_: IllegalArgumentException) {
                    return null
                }
            if (bytes.size != TOKEN_BYTES) return null
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        }

        /** Whether [token] may still be spent at [at]: not spent, and not expired. */
        fun isOpen(
            token: UserEmailToken,
            at: Instant,
        ): Boolean = token.usedAt == null && at.isBefore(token.expiresAt)
    }
}
