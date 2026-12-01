package com.synder.cruise.security

import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.controller.AuthController
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.service.AuthService
import com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * Sign-in, token refresh and the code exchange shared one bucket of ten calls a minute for everybody: a dozen people
 * refreshing after lunch turned two of them away, and a script guessing one email's password locked everybody's refresh
 * out for the rest of the minute. Each caller has a budget of its own — and each endpoint its own count, so a flood at the
 * sign-in form, which nobody has to be signed in to reach, uses up nobody's token renewal.
 */
class SignInLimitsEndpointTest {
    private val jwt = JwtTokenProvider("sign-in-limits-test-secret-long-enough-for-hs256", 900_000, 604_800_000)
    private val mvc =
        MockMvcBuilders
            .standaloneSetup(
                AuthController(
                    mock(AuthService::class.java),
                    mock(OAuth2AuthenticationSuccessHandler::class.java),
                    AllowedEmailDomains(domains = "acme.example"),
                    SignInLimits(jwt),
                    mock(SignUpSettings::class.java),
                    mock(EmailSettings::class.java),
                    PendingAuthCodes(),
                    mock(AccessTokenAuthenticator::class.java),
                    mock(SignInProviders::class.java),
                    SecurityContexts(),
                ),
            ).setControllerAdvice(ErrorHandlingControllerAdvice())
            .build()

    @Test
    fun `people refreshing their tokens do not share a budget`() {
        val kate = jwt.generateRefreshToken("kate@acme.example")
        val anna = jwt.generateRefreshToken("anna@acme.example")
        repeat(SignInLimits.PER_CALLER) { assertThat(refresh(kate).status).isEqualTo(200) }

        assertThat(refresh(kate).status).isEqualTo(429)
        assertThat(refresh(anna).status).isEqualTo(200)
    }

    @Test
    fun `password guesses at one email are cut off without stopping anybody else`() {
        repeat(SignInLimits.PER_CALLER) { assertThat(login("kate@acme.example").status).isEqualTo(200) }

        assertThat(login("Kate@Acme.example").status).isEqualTo(429)
        assertThat(login("anna@acme.example").status).isEqualTo(200)
        assertThat(refresh(jwt.generateRefreshToken("kate@acme.example")).status).isEqualTo(200)
    }

    /** The hole this closes: every endpoint met one ceiling, and the sign-in form could fill it for all of them. */
    @Test
    fun `a flood at the sign-in form stops the form, not the people renewing their tokens nor the code exchange`() {
        val kate = jwt.generateRefreshToken("kate@acme.example")
        var asked = 0
        // As many addresses as it takes to reach the form's ceiling: one address alone is cut off long before it.
        for (address in 1..SignInLimits.OVERALL / SignInLimits.PER_ADDRESS) {
            repeat(SignInLimits.PER_ADDRESS) { assertThat(login("guess-${asked++}@acme.example", from = "203.0.113.$address").status).isEqualTo(200) }
        }

        assertThat(login("one-more@acme.example", from = "198.51.100.200").status).describedAs("the form's own ceiling").isEqualTo(429)
        assertThat(refresh(kate).status).describedAs("a signed-in person's renewal").isEqualTo(200)
        assertThat(
            refresh("not-a-token", from = "198.51.100.201").status,
        ).describedAs("an unsigned token: refused as invalid, not as too many").isEqualTo(200)
        assertThat(exchange(from = "198.51.100.202").status).describedAs("the code exchange").isEqualTo(401)
    }

    @Test
    fun `one address trying many emails is cut off at the address, and another address is not`() {
        repeat(SignInLimits.PER_ADDRESS) { assertThat(login("guess-$it@acme.example", from = "203.0.113.9").status).isEqualTo(200) }

        assertThat(login("kate@acme.example", from = "203.0.113.9").status).isEqualTo(429)
        assertThat(login("kate@acme.example", from = "203.0.113.10").status).describedAs("the email's own budget is untouched").isEqualTo(200)
    }

    @Test
    fun `code exchanges are counted by the client's address`() {
        repeat(SignInLimits.PER_ADDRESS) { assertThat(exchange(from = "203.0.113.5").status).isEqualTo(401) }

        assertThat(exchange(from = "203.0.113.5").status).isEqualTo(429)
        assertThat(exchange(from = "203.0.113.6").status).isEqualTo(401)
    }

    @Test
    fun `a refresh token this portal did not sign counts against the address, not against a user`() {
        repeat(SignInLimits.PER_CALLER) { refresh("not-a-token", from = "203.0.113.7") }

        assertThat(refresh("not-a-token", from = "203.0.113.7").status).isEqualTo(429)
        assertThat(refresh(jwt.generateRefreshToken("kate@acme.example"), from = "203.0.113.7").status).isEqualTo(200)
    }

    @Test
    fun `a refused call says when to come back`() {
        repeat(SignInLimits.PER_CALLER) { login("kate@acme.example") }

        val refused = login("kate@acme.example")

        assertThat(refused.status).isEqualTo(429)
        assertThat(refused.getHeader("Retry-After")?.toInt()).isBetween(1, 60)
    }

    private fun refresh(
        token: String,
        from: String = "198.51.100.1",
    ) = call(post("/api/auth/refresh").content("""{"refreshToken":"$token"}"""), from)

    private fun login(
        email: String,
        from: String = "198.51.100.1",
    ) = call(post("/api/auth/login").content("""{"email":"$email","password":"guess"}"""), from)

    private fun exchange(from: String) = call(post("/api/auth/oauth2/exchange").param("code", "used-code"), from)

    private fun call(
        request: MockHttpServletRequestBuilder,
        from: String,
    ): MockHttpServletResponse =
        mvc
            .perform(request.contentType(MediaType.APPLICATION_JSON).with(RequestPostProcessor { it.apply { remoteAddr = from } }))
            .andReturn()
            .response
}
