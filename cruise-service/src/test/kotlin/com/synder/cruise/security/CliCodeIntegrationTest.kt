package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Date
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * The Cruise CLI's password route: the CLI page signs in by password, asks `POST /api/auth/cli-code` for a
 * one-time code and hands it to the CLI's loopback; the CLI redeems it at `/api/auth/oauth2/exchange` — the same code a
 * Google sign-in hands it — for the person's own tokens, once. The code needs a signed-in person, in an organization or not,
 * and an access token that sign-in made in the last minute.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class CliCodeIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Value("\${jwt.secret}")
    lateinit var secret: String

    private val http = HttpClient.newHttpClient()
    private val person = "cli-code-${UUID.randomUUID().toString().take(8)}@acme.example"

    @AfterEach
    fun tearDown() {
        users.findByEmail(person)?.let(users::delete)
    }

    /** The portal's own address: what a page of it names as its origin. */
    private val portal: String get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private fun post(
        path: String,
        authorization: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> = send("POST", path, authorization, headers)

    private fun send(
        method: String,
        path: String,
        authorization: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("$portal$path")).method(method, HttpRequest.BodyPublishers.noBody())
        authorization?.let { request.header("Authorization", it) }
        headers.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = ObjectMapper().readTree(body())

    /** An access token of [email]'s the portal signed at [madeAt], at their account's credentials version, valid for an hour from then. */
    private fun accessTokenMadeAt(
        email: String,
        madeAt: Instant,
    ): String =
        Jwts
            .builder()
            .subject(email)
            .claim("type", "access")
            .claim(JwtTokenProvider.CREDENTIALS_VERSION, users.credentialsVersionOf(email))
            .issuedAt(Date.from(madeAt))
            .expiration(Date.from(madeAt.plusSeconds(3600)))
            .signWith(Keys.hmacShaKeyFor(secret.toByteArray()))
            .compact()

    @Test
    fun `a signed-in person gets a one-time code the CLI redeems for their own tokens, and nobody else gets one`() {
        users.save(User(email = person, authProvider = AuthProvider.LOCAL))
        assertThat(post("/api/auth/cli-code").statusCode()).describedAs("nobody signed in").isEqualTo(401)
        assertThat(users.findByEmail(person)!!.lastSeenAt).isNull()

        val issued = post("/api/auth/cli-code", "Bearer ${tokens.accessTokenOf(person, users)}")

        assertThat(issued.statusCode()).isEqualTo(200)
        assertThat(users.findByEmail(person)!!.lastSeenAt).describedAs("last active: the CLI's code carries new tokens").isNotNull()
        val code = issued.json().path("code").asText()
        val redeemed = post("/api/auth/oauth2/exchange?code=$code")
        assertThat(redeemed.statusCode()).isEqualTo(200)
        assertThat(tokens.getEmailFromToken(redeemed.json().path("accessToken").asText())).isEqualTo(person)
        assertThat(tokens.getEmailFromToken(redeemed.json().path("refreshToken").asText())).isEqualTo(person)
        assertThat(post("/api/auth/oauth2/exchange?code=$code").statusCode()).describedAs("once").isEqualTo(401)
    }

    /**
     * A code made for the CLI is the CLI's to redeem: a web page that presents it — a link with somebody's own fresh code,
     * opened in another person's browser — gets nothing, and the code is spent. A browser says a page is asking (`Origin`,
     * `Sec-Fetch-Site`), and no page's script can take that off.
     */
    @Test
    fun `the CLI's code opens for the CLI and for no web page`() {
        users.save(User(email = person, authProvider = AuthProvider.LOCAL))
        val code = { post("/api/auth/cli-code", "Bearer ${tokens.accessTokenOf(person, users)}").json().path("code").asText() }

        for (page in listOf(mapOf("Origin" to portal), mapOf("Sec-Fetch-Site" to "same-origin"))) {
            val planted = code()
            assertThat(post("/api/auth/oauth2/exchange?code=$planted", headers = page).statusCode()).describedAs("$page").isEqualTo(401)
            assertThat(post("/api/auth/oauth2/exchange?code=$planted").statusCode()).describedAs("spent by the attempt").isEqualTo(401)
        }
        assertThat(post("/api/auth/oauth2/exchange?code=${code()}").statusCode()).describedAs("the CLI itself").isEqualTo(200)
    }

    /**
     * A code turns an access token into a pair whose refresh token renews itself for good: only a token the CLI page's own
     * sign-in has just made gets one. Any other — copied from a browser, kept by somebody — is an hour's access, no more.
     */
    @Test
    fun `an access token made two minutes ago gets no code, though it opens the API`() {
        users.save(User(email = person, authProvider = AuthProvider.LOCAL))
        val old = accessTokenMadeAt(person, Instant.now().minusSeconds(120))

        assertThat(send("GET", "/api/auth/me", "Bearer $old").statusCode()).isEqualTo(200)
        assertThat(post("/api/auth/cli-code", "Bearer $old").statusCode()).isEqualTo(401)
        assertThat(post("/api/auth/cli-code", "Bearer ${accessTokenMadeAt(person, Instant.now())}").statusCode()).isEqualTo(200)
    }
}
