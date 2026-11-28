package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.RefreshSessionsService
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles

/**
 * Refresh tokens used once, and signing out on the server (security review of 16 November), over HTTP: a refresh hands out
 * the next token; the one it used refreshes again only within the grace two tabs need, and later ends the whole session; a
 * sign-out ends the session; a token that carries no session is refused, and signing out with it ends nothing. The context
 * is PasswordSignInIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class RefreshSessionsServiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var dataSource: DataSource

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val kate = "refresh-kate-${UUID.randomUUID().toString().take(8)}@acme.example"
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        users.save(
            User(
                email = kate,
                password = passwords.encode("kate's own password"),
                authProvider = AuthProvider.LOCAL,
                emailVerifiedAt = Instant.now(),
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        users.findByEmail(kate)?.let(users::delete)
    }

    @Test
    fun `a refresh hands out the next token, and the one it used ends the session when it is used again later`() {
        val signedIn = signIn()

        val first = refresh(signedIn)
        assertThat(first.statusCode()).describedAs(first.body()).isEqualTo(200)
        val next = first.json().path("refreshToken").asText()
        assertThat(next).isNotEqualTo(signedIn)

        assertThat(refresh(signedIn).statusCode()).describedAs("another tab, at the same moment").isEqualTo(200)

        jdbc.update("UPDATE refresh_tokens SET used_at = used_at - interval '2 minutes' WHERE used_at IS NOT NULL")
        val copy = refresh(signedIn)
        assertThat(copy.statusCode()).isEqualTo(400)
        assertThat(copy.json().path("message").asText())
            .isEqualTo("This session was ended because its refresh token was used twice: sign in again")
        val after = refresh(next)
        assertThat(after.statusCode()).describedAs("the session is over for its owner too").isEqualTo(400)
        assertThat(after.json().path("message").asText()).isEqualTo("This session has ended: sign in again")
    }

    @Test
    fun `signing out ends the session on the server, and other sign-ins go on`() {
        val tab = signIn()
        val laptop = signIn()

        assertThat(post("/api/auth/logout", tab).statusCode()).isEqualTo(204)

        assertThat(refresh(tab).statusCode()).isEqualTo(400)
        assertThat(refresh(laptop).statusCode()).describedAs("another sign-in of hers").isEqualTo(200)
        assertThat(post("/api/auth/logout", "not a token").statusCode()).describedAs("answered alike").isEqualTo(204)
        val rows = jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Int::class.java)
        assertThat(post("/api/auth/logout", tokens.generateAccessToken(kate)).statusCode()).isEqualTo(204)
        assertThat(
            jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Int::class.java),
        ).describedAs("an access token is no session").isEqualTo(rows)
    }

    @Test
    fun `a token that carries no session is refused, and signing out with it ends nothing`() {
        val live = signIn()
        val rows = jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Int::class.java)
        val sessionless = tokens.refreshTokenOf(kate, users)

        val refused = refresh(sessionless)
        assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(400)
        assertThat(refused.body()).contains(RefreshSessionsService.ENDED)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Int::class.java)).describedAs("no row is made for it").isEqualTo(rows)

        post("/api/auth/logout", sessionless)
        assertThat(refresh(live).statusCode()).describedAs("the person's real session goes on").isEqualTo(200)
    }

    private fun signIn(): String {
        val response = post("/api/auth/login", null, mapOf("email" to kate, "password" to "kate's own password"))
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json().path("refreshToken").asText()
    }

    private fun refresh(token: String) = post("/api/auth/refresh", token)

    private fun post(
        path: String,
        refreshToken: String?,
        body: Map<String, String> = mapOf("refreshToken" to refreshToken.orEmpty()),
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
