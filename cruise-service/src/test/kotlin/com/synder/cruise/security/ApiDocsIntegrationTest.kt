package com.synder.cruise.security

import com.fasterxml.jackson.databind.ObjectMapper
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
 * The API's description (`/v3/api-docs`) and Swagger UI are for people signed in to the portal — in a browser by their
 * session, from the CLI or a script by their access token. Nobody else learns the API's shape, the admin and agent
 * endpoints included.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class ApiDocsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var userRepository: UserRepository

    @Autowired lateinit var roleRepository: RoleRepository

    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider

    private val email = "api-docs-test@acme.example"

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @AfterEach
    fun cleanUp() {
        userRepository.findByEmail(email)?.let(userRepository::delete)
    }

    private fun get(
        path: String,
        token: String? = null,
        accept: String? = null,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
        token?.let { request.header("Authorization", "Bearer $it") }
        accept?.let { request.header("Accept", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun signedIn(): String {
        val role = requireNotNull(roleRepository.findByName(Roles.DEVELOPER))
        userRepository.save(User(email = email, authProvider = AuthProvider.LOCAL, enabled = true, roles = mutableSetOf(role)))
        return jwtTokenProvider.accessTokenOf(email, userRepository)
    }

    @Test
    fun `the API description is refused to a caller who is not signed in`() {
        val response = get("/v3/api-docs")

        assertThat(response.statusCode()).isEqualTo(401)
    }

    /** Behind nginx the address the backend sees is not the one callers use: the description names none of its own. */
    @Test
    fun `a signed-in caller reads the API description, which points at the portal it came from`() {
        val response = get("/v3/api-docs", token = signedIn())

        assertThat(response.statusCode()).isEqualTo(200)
        val doc = ObjectMapper().readTree(response.body())
        assertThat(doc.path("servers").map { it.path("url").asText() }).containsExactly("/")
        assertThat(doc.path("paths").has("/api/delivery/{id}/log")).isTrue()
    }

    @Test
    fun `Swagger UI is served to a signed-in caller, and a browser that is not signed in is sent to sign in`() {
        assertThat(get("/swagger-ui/index.html", token = signedIn()).statusCode()).isEqualTo(200)

        val anonymous = get("/swagger-ui/index.html", accept = "text/html")
        assertThat(anonymous.statusCode()).isEqualTo(302)
        assertThat(anonymous.headers().firstValue("Location").orElse("")).contains("/oauth2/authorization/")
    }
}
