package com.synder.cruise.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.stereotype.Component

/**
 * JSON refusals for everything under `/api/`. Spring's oauth2Login installs a redirect-to-Google entry point for
 * the whole application; a browser following it lands on the sign-in page, but a CLI or an agent ends up holding
 * a 302 it cannot act on. These two answer API callers the way ErrorHandlingControllerAdvice does: a status code
 * and `{"message": ..., "errors": null}`.
 */
@Component
class ApiAuthenticationEntryPoint : AuthenticationEntryPoint {
    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: AuthenticationException,
    ) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        response.writeApiError(HttpStatus.UNAUTHORIZED, "Authentication required")
    }
}
