package com.synder.cruise.security

import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.controller.AuthController
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.service.AuthService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession

/** Signing out ends the browser's session as well as the refresh token's: a session cookie authenticates nothing after it. */
class AuthLogoutTest {
    private val authService = mock(AuthService::class.java)

    private val controller =
        AuthController(
            authService,
            mock(OAuth2AuthenticationSuccessHandler::class.java),
            mock(AllowedEmailDomains::class.java),
            mock(SignInLimits::class.java),
            mock(SignUpSettings::class.java),
            mock(EmailSettings::class.java),
            PendingAuthCodes(),
            mock(AccessTokenAuthenticator::class.java),
            mock(SignInProviders::class.java),
            SecurityContexts(),
        )

    @Test
    fun `signing out ends the browser's session too`() {
        val session = MockHttpSession()
        val request = MockHttpServletRequest().apply { setSession(session) }

        controller.logout(RefreshTokenRequest("refresh-token"), request, MockHttpServletResponse())

        verify(authService).signOut("refresh-token")
        assertThat(session.isInvalid).isTrue()
    }

    @Test
    fun `signing out without a session makes none`() {
        val request = MockHttpServletRequest()

        controller.logout(RefreshTokenRequest("refresh-token"), request, MockHttpServletResponse())

        assertThat(request.getSession(false)).isNull()
    }
}
