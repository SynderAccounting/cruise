package com.synder.cruise.security

import com.synder.cruise.security.dto.AuthResponse
import jakarta.servlet.http.Cookie
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/** A request of the browser that received [signIn]: it carries the cookies that response set — the one-time code's among them. */
internal fun browserOf(signIn: MockHttpServletResponse): MockHttpServletRequest =
    MockHttpServletRequest().apply {
        val cookies =
            signIn.getHeaders(HttpHeaders.SET_COOKIE).mapNotNull { header ->
                header
                    .substringBefore(';')
                    .split('=', limit = 2)
                    .takeIf { it.size == 2 && it[1].isNotEmpty() }
                    ?.let { Cookie(it[0], it[1]) }
            }
        if (cookies.isNotEmpty()) setCookies(*cookies.toTypedArray())
    }

/** The tokens behind the code [signIn] redirects with, exchanged in the browser that signed in; null when the exchange is refused. */
internal fun OAuth2AuthenticationSuccessHandler.exchange(signIn: MockHttpServletResponse): AuthResponse? =
    exchangeCode(requireNotNull(signIn.redirectedUrl).substringAfter("code="), browserOf(signIn), MockHttpServletResponse())
