package com.synder.cruise.security

import com.synder.cruise.security.dto.AuthResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * The one-time codes that carry a sign-in's tokens to whoever finishes it — each for a minute, each once.
 *
 * There are two kinds, because two different things finish a sign-in:
 * - **a browser** — after Google, GitHub or Atlassian, or a mailed link. Its code is in the address the browser is sent
 *   back to, and a nonce is in an HttpOnly cookie the same response sets ([issue]). Both must come back ([redeem]), so the
 *   code opens nothing in another browser: a link made from somebody's own fresh code cannot sign a stranger's browser
 *   into that account, and a link that leaked is of no use to whoever found it.
 * - **the Cruise CLI** — its page asks for a code for the person signed in a moment ago ([issueForCli]) and hands it to
 *   the CLI's loopback. The CLI holds no cookie: its code is redeemed by a caller that is not a web page, and refused to
 *   every page ([redeem]'s `fromPage`) — so it, too, cannot be planted in a browser.
 *
 * A code is spent by any attempt to redeem it, so it cannot be guessed against. In memory: a restart forgets them, and the
 * person signs in again.
 */
@Component
class PendingAuthCodes(
    private val ttl: Duration,
    private val now: () -> Instant,
) {
    /** The one Spring uses: a minute, on the system clock. */
    @Autowired
    constructor() : this(TTL, Instant::now)

    private class Pending(
        val tokens: AuthResponse,
        val issuedAt: Instant,
    )

    private val forBrowsers = OneTimeStore<AuthResponse>(ttl, now)
    private val forCli = ConcurrentHashMap<String, Pending>()

    /** A code for a browser's sign-in: its value goes in the address, its nonce in that browser's cookie. */
    fun issue(tokens: AuthResponse): OneTimeStore.Issued = forBrowsers.issue(tokens)

    /** A code for the Cruise CLI, for the person its page has just signed in. */
    fun issueForCli(tokens: AuthResponse): String {
        evictExpired()
        val code = UUID.randomUUID().toString()
        forCli[code] = Pending(tokens, now())
        return code
    }

    /**
     * The tokens behind [code], once. A browser's code needs [nonce] — the one in the cookie of the browser that signed in;
     * the CLI's code is refused when a web page presents it ([fromPage]). Null for an unknown, used or expired code, and
     * for either refusal — and the code is spent whichever it was.
     */
    fun redeem(
        code: String,
        nonce: String?,
        fromPage: Boolean,
    ): AuthResponse? {
        val cli = forCli.remove(code)
        evictExpired()
        if (cli != null) return cli.takeUnless { fromPage || isExpired(it) }?.tokens
        return forBrowsers.redeem(code, nonce)
    }

    private fun isExpired(pending: Pending): Boolean = Duration.between(pending.issuedAt, now()) > ttl

    private fun evictExpired() {
        forCli.values.removeIf(::isExpired)
    }

    companion object {
        /** How long a code lives: the trip from the sign-in back to the page, or to the CLI's loopback. */
        val TTL: Duration = Duration.ofSeconds(60)
    }
}
