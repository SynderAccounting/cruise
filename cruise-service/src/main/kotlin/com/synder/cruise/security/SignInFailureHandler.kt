package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger {}

/**
 * A sign-in through a service that did not finish — the person cancelled on the service's page, the service refused the
 * code, GitHub's addresses could not be read: back to the portal's sign-in page, which says so
 * (`provider_failed`), instead of Spring's default page on the API's host. One that started from Link in My Profile goes
 * back to My Profile instead (`link_failed`). Whatever Spring kept of the attempt in the browser's session is ended.
 */
@Component
class SignInFailureHandler(
    @Value("\${app.frontend-url:http://localhost:5173}")
    private val frontendUrl: String,
    private val intents: SignInIntents,
    private val securityContexts: SecurityContexts,
) : AuthenticationFailureHandler {
    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) {
        val provider = SignInProvider.ofRegistration(request.requestURI.substringAfterLast('/'))
        val linking = intents.takeLinkCode(request, provider?.registrationId) != null
        securityContexts.forget(request, response)
        log.warn { "${provider?.title ?: "OAuth2"} sign-in did not finish: ${exception.message}" }
        val name = provider?.registrationId ?: SignInProvider.GOOGLE.registrationId
        if (linking) {
            intents.clearLinkCookie(request, response)
            response.sendRedirect("$frontendUrl/?signInMethods=$name&linkError=link_failed")
        } else {
            response.sendRedirect("$frontendUrl/login?error=provider_failed&provider=$name")
        }
    }
}
