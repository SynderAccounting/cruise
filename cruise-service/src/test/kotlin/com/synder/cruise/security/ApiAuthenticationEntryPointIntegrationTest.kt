package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * oauth2Login answers every unauthenticated request with a redirect to Google. A terminal client needs the API
 * (everything under `/api/`) to say 401 in the same JSON shape as every other refusal, while browsers navigating
 * to a page keep the redirect. Only a real filter chain over HTTP can vouch for which entry point wins.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class ApiAuthenticationEntryPointIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var userRepository: UserRepository

    @Autowired lateinit var roleRepository: RoleRepository

    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider

    private val email = "api-entry-point-test@acme.example"
    private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @AfterEach
    fun cleanUp() {
        userRepository.findByEmail(email)?.let(userRepository::delete)
    }

    private fun get(
        path: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse<String> {
        val port = environment.getRequiredProperty("local.server.port")
        val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `an API call without a token is a JSON 401, not a redirect`() {
        val response = get("/api/auth/me")

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.headers().firstValue("Location")).isEmpty()
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer")
        assertThat(response.body()).isEqualTo("""{"message":"Authentication required","errors":null}""")
    }

    @Test
    fun `an API call with a garbage token is a JSON 401`() {
        val response = get("/api/delivery/page", "Authorization" to "Bearer not-a-jwt")

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.body()).isEqualTo("""{"message":"Authentication required","errors":null}""")
    }

    /** An access token lives for an hour, and disabling its user has to take effect before that. */
    @Test
    fun `an access token stops working the moment its user is disabled`() {
        val role = requireNotNull(roleRepository.findByName(Roles.USER))
        val user = userRepository.save(User(email = email, authProvider = AuthProvider.LOCAL, roles = mutableSetOf(role)))
        val token = jwtTokenProvider.accessTokenOf(email, userRepository)
        assertThat(get("/api/auth/me", "Authorization" to "Bearer $token").statusCode()).isEqualTo(200)

        user.enabled = false
        userRepository.save(user)
        val response = get("/api/auth/me", "Authorization" to "Bearer $token")

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.body()).isEqualTo("""{"message":"Authentication required","errors":null}""")
    }

    @Test
    fun `a user token on the agent API is a JSON 403`() {
        val role = requireNotNull(roleRepository.findByName(Roles.USER))
        userRepository.save(User(email = email, authProvider = AuthProvider.LOCAL, roles = mutableSetOf(role)))
        val token = jwtTokenProvider.accessTokenOf(email, userRepository)

        val response = get("/api/agent/implement/available", "Authorization" to "Bearer $token")

        assertThat(response.statusCode()).isEqualTo(403)
        assertThat(response.body()).isEqualTo("""{"message":"Access denied","errors":null}""")
    }

    @Test
    fun `a browser navigation outside the API still redirects to Google`() {
        val response = get("/some-page", "Accept" to "text/html")

        assertThat(response.statusCode()).isEqualTo(302)
        assertThat(response.headers().firstValue("Location").orElse("")).endsWith("/oauth2/authorization/google")
    }

    @Test
    fun `a non-API request without an HTML Accept header gets the JSON 401 fallback`() {
        val response = get("/some-page")

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.headers().firstValue("Location")).isEmpty()
        assertThat(response.body()).isEqualTo("""{"message":"Authentication required","errors":null}""")
    }
}
