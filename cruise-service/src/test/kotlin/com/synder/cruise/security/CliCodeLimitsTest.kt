package com.synder.cruise.security

import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.controller.AuthController
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AppUserDetailsService
import com.synder.cruise.security.service.AuthService
import com.synder.cruise.security.service.LastSeen
import com.synder.cruise.security.service.OpenInvitations
import com.synder.cruise.security.service.OrganizationCreationRule
import com.synder.cruise.shared.exception.TooManyRequestsException
import com.synder.cruise.tenancy.service.TenantAccessService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.AuthenticationManager

/**
 * A CLI code is a token pair, so it is counted like a refresh — against the person it is made for — as well as against the
 * client's address: a holder of one fresh token who rotates addresses still mints no more than
 * [SignInLimits.PER_CALLER] pairs a minute.
 */
class CliCodeLimitsTest {
    private val jwt = JwtTokenProvider("cli-code-limits-test-secret-long-enough-for-hs256", 900_000, 604_800_000)
    private val users = mock(UserRepository::class.java)
    private val controller =
        AuthController(
            AuthService(
                users,
                jwt,
                mock(AuthenticationManager::class.java),
                AllowedEmailDomains(domains = "acme.example"),
                mock(TenantAccessService::class.java),
                mock(SignUpSettings::class.java),
                mock(OpenInvitations::class.java),
                mock(OrganizationCreationRule::class.java),
                mock(LastSeen::class.java),
                unrecordedSessions(jwt),
            ),
            mock(OAuth2AuthenticationSuccessHandler::class.java),
            AllowedEmailDomains(domains = "acme.example"),
            SignInLimits(jwt),
            mock(SignUpSettings::class.java),
            mock(EmailSettings::class.java),
            PendingAuthCodes(),
            AccessTokenAuthenticator(jwt, AppUserDetailsService(users)),
            mock(SignInProviders::class.java),
            SecurityContexts(),
        )

    private val kate = "kate@acme.example"
    private val anna = "anna@acme.example"

    init {
        listOf(kate, anna).forEach { email -> `when`(users.findByEmail(email)).thenReturn(User(email = email)) }
    }

    /** A CLI code for [email]'s fresh access token, asked for from [clientAddress]. */
    private fun code(
        email: String,
        clientAddress: String,
    ) = controller.cliCode("Bearer ${jwt.generateAccessToken(email)}", MockHttpServletRequest().apply { remoteAddr = clientAddress })

    @Test
    fun `codes are counted against the person, whatever addresses they come from`() {
        repeat(SignInLimits.PER_CALLER) { code(kate, "203.0.113.$it") }

        assertThatThrownBy { code(kate, "203.0.113.99") }.isInstanceOf(TooManyRequestsException::class.java)
        assertThat(code(anna, "203.0.113.99").code).isNotBlank()
    }
}
