package com.synder.cruise.security

import org.springframework.http.HttpStatus

/**
 * A refusal of an account endpoint (sign-up, a mailed link) with the reason's [code] for the page and a sentence it shows as
 * it is: `SIGNUP_CLOSED` and `DOMAIN_NOT_ALLOWED` (403), `TOKEN_EXPIRED` and `USE_GOOGLE` (410), `TOKEN_INVALID` (400).
 * Answered in the API's refusal shape, `{message, code}`, by the endpoints' controller.
 */
class AccountRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val SIGNUP_CLOSED = "SIGNUP_CLOSED"
        const val DOMAIN_NOT_ALLOWED = "DOMAIN_NOT_ALLOWED"
        const val TOKEN_EXPIRED = "TOKEN_EXPIRED"
        const val TOKEN_INVALID = "TOKEN_INVALID"
        const val USE_GOOGLE = "USE_GOOGLE"

        fun signUpClosed() = AccountRefusal(HttpStatus.FORBIDDEN, SIGNUP_CLOSED, "Cruise isn't open for new accounts yet.")

        fun domainNotAllowed(domains: AllowedEmailDomains) = AccountRefusal(HttpStatus.FORBIDDEN, DOMAIN_NOT_ALLOWED, domains.refusal())

        fun tokenExpired() = AccountRefusal(HttpStatus.GONE, TOKEN_EXPIRED, "This link has expired or was already used.")

        fun tokenInvalid() = AccountRefusal(HttpStatus.BAD_REQUEST, TOKEN_INVALID, "This link isn't valid.")

        /**
         * A mailed link of an account of a company domain, which its Google Workspace alone opens:
         * answered as a link that cannot be used, pointing to Google.
         */
        fun useGoogle() =
            AccountRefusal(
                HttpStatus.GONE,
                USE_GOOGLE,
                "This address signs in with Google. Continue with Google, using your Workspace account.",
            )
    }
}
