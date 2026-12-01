package com.synder.cruise.security

import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.controller.AuthController
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.service.AuthService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * What the sign-in screen and the CLI learn before anybody has signed in: which email domains this portal lets in — both
 * used to print "@acme.example" whatever the portal allowed — and whether its sign-up form makes accounts
 * and which pages it links under "Create account".
 */
class AuthOptionsEndpointTest {
    private val signUp: SignUpSettings = mock(SignUpSettings::class.java)

    private val providers: SignInProviders = mock(SignInProviders::class.java)

    init {
        `when`(signUp.mode()).thenReturn(SignupMode.CLOSED)
        `when`(providers.available()).thenReturn(listOf(SignInProvider.GOOGLE, SignInProvider.GITHUB))
    }

    private fun optionsOf(domains: AllowedEmailDomains): String {
        val controller =
            AuthController(
                mock(AuthService::class.java),
                mock(OAuth2AuthenticationSuccessHandler::class.java),
                domains,
                mock(SignInLimits::class.java),
                signUp,
                mock(EmailSettings::class.java),
                PendingAuthCodes(),
                mock(AccessTokenAuthenticator::class.java),
                providers,
                SecurityContexts(),
            )
        val mvc = MockMvcBuilders.standaloneSetup(controller).build()
        return mvc
            .perform(get("/api/auth/options"))
            .andReturn()
            .response.contentAsString
    }

    @Test
    fun `the options name the domains this portal lets in, and that its sign-up is closed`() {
        assertEquals(
            """{"allowedEmailDomains":["acme.example","acme.test"],"signupMode":"CLOSED","signUp":false,"termsUrl":null,"privacyUrl":null,"emailDelivery":false,"providers":["GOOGLE","GITHUB"]}""",
            optionsOf(AllowedEmailDomains(domains = "acme.example,acme.test")),
        )
    }

    @Test
    fun `a portal open to any account says so with a star, and an open sign-up names its pages`() {
        `when`(signUp.mode()).thenReturn(SignupMode.INVITE_ONLY)
        `when`(signUp.termsUrl()).thenReturn("https://example.com/terms")

        assertEquals(
            """{"allowedEmailDomains":["*"],"signupMode":"INVITE_ONLY","signUp":true,"termsUrl":"https://example.com/terms","privacyUrl":null,"emailDelivery":false,"providers":["GOOGLE","GITHUB"]}""",
            optionsOf(AllowedEmailDomains(domains = "*")),
        )
    }
}
