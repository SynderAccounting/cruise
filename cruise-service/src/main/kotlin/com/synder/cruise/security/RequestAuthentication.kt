package com.synder.cruise.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextHolderStrategy
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository

/**
 * Who one request is, decided by a filter for that request alone: an access token's user, an agent, the user a browser's
 * sign-in names, or nobody.
 *
 * The decision goes into a security context of the request's own, never onto the one Spring loaded: for a browser that
 * one is its HTTP session's own object, and an authentication set on it was in the session from then on — the browser's
 * cookie alone was that user, or that agent. Nothing saves the request's context into the session either (see
 * [SecurityConfiguration]). It is kept as a request attribute instead, as Spring's own bearer-token filter keeps its: an
 * error page the request is forwarded to still knows the caller of a request that came without a session — an agent's,
 * the CLI's — where the session's context is the only other place Spring would look.
 */
internal class RequestAuthentication(
    private val contexts: SecurityContextHolderStrategy = SecurityContextHolder.getContextHolderStrategy(),
) {
    private val requestContexts = RequestAttributeSecurityContextRepository()

    /** [request] is [authentication], and only it. */
    fun authenticate(
        authentication: Authentication,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val context = contexts.createEmptyContext().apply { this.authentication = authentication }
        contexts.context = context
        requestContexts.saveContext(context, request, response)
    }

    /** The request is nobody, whatever its session holds. */
    fun refuse() = contexts.clearContext()
}
