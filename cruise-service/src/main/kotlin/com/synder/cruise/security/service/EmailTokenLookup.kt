package com.synder.cruise.security.service

import com.synder.cruise.security.domain.UserEmailToken

/** What a token a link carried turned out to be, for the purpose it was sent with. */
sealed interface EmailTokenLookup {
    /** Not spent and not expired: it may be spent now. */
    data class Open(
        val token: UserEmailToken,
    ) : EmailTokenLookup

    /** Spent or expired. */
    data class Closed(
        val token: UserEmailToken,
    ) : EmailTokenLookup

    /** No token of the portal's for that purpose: mistyped, cut short, or never issued. */
    data object Unknown : EmailTokenLookup
}
