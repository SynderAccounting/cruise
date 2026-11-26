package com.synder.cruise.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.DelegatingSecurityContextRepository
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.stereotype.Component

/**
 * Where the security chain keeps who a browser is between its requests: its HTTP session, then the request's own attributes
 * — what Spring sets up by itself for a chain that makes sessions as they are needed. [SecurityConfiguration] sets this one
 * explicitly, so that [forget] clears a sign-in through the very [repository] Spring saved it into.
 */
@Component
class SecurityContexts {
    val repository: SecurityContextRepository =
        DelegatingSecurityContextRepository(
            HttpSessionSecurityContextRepository().apply { setDisableUrlRewriting(true) },
            RequestAttributeSecurityContextRepository(),
        )

    private val contexts = SecurityContextHolder.getContextHolderStrategy()

    /**
     * Undoes a sign-in Spring has already kept for [request]: a Google sign-in is saved into the
     * browser's session before the portal's handler has a say, so a sign-in the handler refuses is undone here — the
     * request's context cleared, an empty one saved where the sign-in was, and the session ended — and its cookie
     * authenticates nothing afterwards.
     */
    fun forget(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        contexts.clearContext()
        repository.saveContext(contexts.createEmptyContext(), request, response)
        request.getSession(false)?.invalidate()
    }
}
