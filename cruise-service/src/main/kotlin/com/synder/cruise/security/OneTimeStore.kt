package com.synder.cruise.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Things a sign-in leaves for the browser to come back for, each behind a secret the browser holds twice: a
 * value in the address — a code, a mailed link's token — and a nonce in an HttpOnly cookie set by the response that
 * started it. Both must match, so a link that reaches another browser — handed to someone on purpose, say — opens
 * nothing there: a link a stranger starts can never bind their service account to somebody else's Cruise account.
 *
 * In memory, like [PendingAuthCodes]: a restart forgets them, and the person starts again. Single-use, each lives [ttl]
 * from the moment it was issued, and only the SHA-256 of a value is kept, so a dump of the map opens nothing.
 */
class OneTimeStore<T : Any>(
    private val ttl: Duration,
    private val now: () -> Instant,
) {
    private class Entry<T>(
        val item: T,
        val nonceHash: ByteArray,
        val issuedAt: Instant,
    )

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    /** A new value and nonce for [item]: the value goes in the address, the nonce in the browser's cookie. */
    fun issue(item: T): Issued {
        evictExpired()
        val value = randomToken()
        val nonce = randomToken()
        entries[hash(value)] = Entry(item, digest(nonce), now())
        return Issued(value, nonce)
    }

    /**
     * The item behind [value], once, when [nonce] is the one it was issued with; null for an unknown, used or expired value,
     * or a wrong or missing nonce. A value is spent by any attempt to redeem it, so it cannot be guessed against.
     */
    fun redeem(
        value: String,
        nonce: String?,
    ): T? {
        val entry = entries.remove(hash(value))
        evictExpired()
        if (entry == null || isExpired(entry) || nonce == null) return null
        return entry.item.takeIf { MessageDigest.isEqual(entry.nonceHash, digest(nonce)) }
    }

    /**
     * The item behind [value] while it is unspent and unexpired, left unspent; null otherwise. No nonce is asked, so it
     * never authorizes anything — [redeem] does: it only says what a returning browser's value is for, so the browser can be
     * sent to the right page, where the redeem then happens.
     */
    fun peek(value: String): T? = entries[hash(value)]?.takeUnless(::isExpired)?.item

    private fun isExpired(entry: Entry<T>): Boolean = Duration.between(entry.issuedAt, now()) > ttl

    private fun evictExpired() {
        entries.values.removeIf(::isExpired)
    }

    data class Issued(
        val value: String,
        val nonce: String,
    )

    private companion object {
        val random = SecureRandom()

        fun randomToken(): String = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

        fun digest(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

        fun hash(text: String): String = digest(text).joinToString("") { "%02x".format(it) }
    }
}
