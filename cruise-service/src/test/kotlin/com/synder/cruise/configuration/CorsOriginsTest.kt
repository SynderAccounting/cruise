package com.synder.cruise.configuration

import com.synder.cruise.security.AgentTokenAuthenticationFilter
import com.synder.cruise.security.ApiAccessDeniedHandler
import com.synder.cruise.security.ApiAuthenticationEntryPoint
import com.synder.cruise.security.GitHubAppCallbackFilter
import com.synder.cruise.security.JiraConnectCallbackFilter
import com.synder.cruise.security.OAuth2AuthenticationSuccessHandler
import com.synder.cruise.security.SecurityConfiguration
import com.synder.cruise.security.SecurityContexts
import com.synder.cruise.security.SignInFailureHandler
import com.synder.cruise.security.SignInIntents
import com.synder.cruise.security.SignInProviders
import com.synder.cruise.security.jwt.JwtAuthenticationFilter
import com.synder.cruise.security.service.ProviderUserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.mock.web.MockHttpServletRequest

/**
 * Where a browser may call the portal from: one list for the security filter, Spring MVC and the WebSocket endpoint. The
 * security filter — which answers every cross-origin request first, /ws included — kept a literal list of its own, so
 * CORS_ALLOWED_ORIGINS could narrow WebSocket but never open the API.
 */
class CorsOriginsTest {
    @Test
    fun `with nothing configured the portal's own address is the list`() {
        assertThat(CorsOrigins(configured = "", frontendUrl = "http://localhost:5173").list).containsExactly("http://localhost:5173")
    }

    @Test
    fun `configured origins come first, read leniently, and the portal's own address is added once`() {
        val origins =
            CorsOrigins(configured = " https://ui.partner.io/ , https://cruise.example.com,", frontendUrl = "https://cruise.example.com/")

        assertThat(origins.list).containsExactly("https://ui.partner.io", "https://cruise.example.com")
    }

    @Test
    fun `an address is reduced to its origin, port included`() {
        assertThat(CorsOrigins.originOf("http://localhost:8080/delivery?x=1")).isEqualTo("http://localhost:8080")
        assertThat(CorsOrigins.originOf("https://cruise.example.com")).isEqualTo("https://cruise.example.com")
        assertThat(CorsOrigins.originOf("")).isNull()
        assertThat(CorsOrigins.originOf("not a url")).isNull()
    }

    @Test
    fun `no portal address and nothing configured leaves only same-origin calls`() {
        assertThat(CorsOrigins(configured = "", frontendUrl = "").list).isEmpty()
    }

    @Test
    fun `the security filter answers by the same list`() {
        val origins = CorsOrigins(configured = "https://ui.partner.io", frontendUrl = "https://cruise.example.com")
        val security =
            SecurityConfiguration(
                mock(JwtAuthenticationFilter::class.java),
                mock(AgentTokenAuthenticationFilter::class.java),
                mock(OAuth2AuthenticationSuccessHandler::class.java),
                mock(SignInFailureHandler::class.java),
                mock(SignInProviders::class.java),
                mock(ProviderUserService::class.java),
                mock(SignInIntents::class.java),
                mock(ApiAuthenticationEntryPoint::class.java),
                mock(ApiAccessDeniedHandler::class.java),
                origins,
                SecurityContexts(),
                JiraConnectCallbackFilter("https://cruise.example.com"),
                GitHubAppCallbackFilter("https://cruise.example.com"),
            )

        val config = security.corsConfigurationSource().getCorsConfiguration(MockHttpServletRequest("GET", "/api/delivery"))

        assertThat(config!!.allowedOrigins).containsExactly("https://ui.partner.io", "https://cruise.example.com")
    }
}
