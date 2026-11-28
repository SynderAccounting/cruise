package com.synder.cruise.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Duration
import java.time.Instant
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.stereotype.Component

/**
 * The two kinds of [OneTimeStore] a sign-in uses, and the cookies of a sign-in — theirs, and that of the one-time code a
 * sign-in ends with ([PendingAuthCodes]): Link in My Profile ([links], five minutes — the trip
 * to the service and back) and the link mailed for an Atlassian sign-in ([confirmations], thirty minutes, as the message
 * says). The link's code rides the authorization request (`?link=`) into the browser's session, where the sign-in's
 * handler finds it ([takeLinkCode]).
 */
@Component
class SignInIntents(
    now: () -> Instant,
) {
    /** The one Spring uses: the system clock. */
    @Autowired
    constructor() : this(Instant::now)

    val links = OneTimeStore<LinkIntent>(LINK_TTL, now)

    val confirmations = OneTimeStore<PendingConfirmation>(CONFIRMATION_TTL, now)

    /** Sets the nonce of a Link in My Profile: sent back on the trip to the service, which starts at `/oauth2/`. */
    fun setLinkCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
        nonce: String,
    ) = setCookie(request, response, LINK_COOKIE, nonce, "/", LINK_TTL)

    /** Sets the nonce of a mailed link: sent only to the endpoint that opens it. */
    fun setConfirmationCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
        nonce: String,
    ) = setCookie(request, response, CONFIRMATION_COOKIE, nonce, CONFIRM_PATH, CONFIRMATION_TTL)

    /**
     * Sets the nonce of a sign-in's one-time code ([PendingAuthCodes]): sent back only to the endpoint that exchanges the
     * code, for the minute the code lives.
     */
    fun setCodeCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
        nonce: String,
    ) = setCookie(request, response, CODE_COOKIE, nonce, EXCHANGE_PATH, PendingAuthCodes.TTL)

    fun codeNonce(request: HttpServletRequest): String? = cookie(request, CODE_COOKIE)

    /** Ends the cookie of a sign-in's code once the code was presented. */
    fun clearCodeCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = setCookie(request, response, CODE_COOKIE, "", EXCHANGE_PATH, Duration.ZERO)

    fun linkNonce(request: HttpServletRequest): String? = cookie(request, LINK_COOKIE)

    fun confirmationNonce(request: HttpServletRequest): String? = cookie(request, CONFIRMATION_COOKIE)

    /** Ends the cookie of a mailed link once it was used, or failed. */
    fun clearConfirmationCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = setCookie(request, response, CONFIRMATION_COOKIE, "", CONFIRM_PATH, Duration.ZERO)

    /** Ends the cookie of a Link in My Profile. */
    fun clearLinkCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = setCookie(request, response, LINK_COOKIE, "", "/", Duration.ZERO)

    /**
     * Keeps the `?link=` code of an authorization request to [registrationId] in the browser's session, for the sign-in's
     * handler — and forgets any code an earlier request kept when this one carries none: a Link abandoned on the service's
     * page must not turn the next sign-in in that browser, perhaps another person's, into a link.
     */
    fun keepLinkCode(
        request: HttpServletRequest,
        registrationId: String?,
    ) {
        val code = request.getParameter(LINK_PARAMETER)?.takeIf { it.isNotBlank() }
        if (code == null || registrationId == null) {
            request.getSession(false)?.removeAttribute(LINK_ATTRIBUTE)
            return
        }
        request.getSession(true).setAttribute(LINK_ATTRIBUTE, "$registrationId$SEPARATOR$code")
    }

    /**
     * The `?link=` code kept in the browser's session for a sign-in with [registrationId], taken out of it; null when the
     * sign-in was no Link in My Profile, or the code was kept for another service.
     */
    fun takeLinkCode(
        request: HttpServletRequest,
        registrationId: String?,
    ): String? {
        val session = request.getSession(false) ?: return null
        val kept = session.getAttribute(LINK_ATTRIBUTE) as? String ?: return null
        session.removeAttribute(LINK_ATTRIBUTE)
        return kept.substringAfter(SEPARATOR).takeIf { registrationId != null && kept.startsWith("$registrationId$SEPARATOR") }
    }

    private fun setCookie(
        request: HttpServletRequest,
        response: HttpServletResponse,
        name: String,
        value: String,
        path: String,
        maxAge: Duration,
    ) {
        val cookie =
            ResponseCookie
                .from(name, value)
                .httpOnly(true)
                .secure(request.isSecure)
                .sameSite("Lax")
                .path(path)
                .maxAge(maxAge)
                .build()
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString())
    }

    private fun cookie(
        request: HttpServletRequest,
        name: String,
    ): String? =
        request.cookies
            ?.firstOrNull { it.name == name }
            ?.value
            ?.takeIf { it.isNotBlank() }

    companion object {
        val LINK_TTL: Duration = Duration.ofMinutes(5)
        val CONFIRMATION_TTL: Duration = Duration.ofMinutes(30)

        /** Where a mailed link is opened (AccountController). */
        const val CONFIRM_PATH = "/api/auth/sign-in/confirm"

        /** Where a sign-in's one-time code is exchanged for its tokens (AuthController). */
        const val EXCHANGE_PATH = "/api/auth/oauth2/exchange"

        /** The authorization request's parameter carrying a Link in My Profile's code. */
        const val LINK_PARAMETER = "link"

        private const val LINK_COOKIE = "cruise_sign_in_link"
        private const val CONFIRMATION_COOKIE = "cruise_sign_in_confirm"
        private const val CODE_COOKIE = "cruise_sign_in_code"
        private const val LINK_ATTRIBUTE = "cruise.sign-in.link"
        private const val SEPARATOR = "|"
    }
}
