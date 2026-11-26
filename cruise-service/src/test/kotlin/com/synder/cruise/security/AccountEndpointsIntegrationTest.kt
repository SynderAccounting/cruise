package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles

/**
 * The account endpoints over HTTP: public — they answer nobody signed in, and a stale token, or another
 * person's, changes nothing — with the refusal's code where there is one, and field errors before anything else. The
 * sign-up mode is CLOSED here, as shipped. Few calls: they all come from this machine's address, whose limits the context
 * shares.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AccountEndpointsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var passwords: PasswordEncoder

    private val http = HttpClient.newHttpClient()
    private val member = "account-endpoints-member@acme.example"
    private val passwordless = "account-endpoints-passwordless@acme.example"
    private val withPassword = "account-endpoints-with-password@acme.example"

    @AfterEach
    fun tearDown() {
        listOf(member, passwordless, withPassword).forEach { address -> users.findByEmail(address)?.let(users::delete) }
    }

    private fun post(
        path: String,
        body: String,
        authorization: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        authorization?.let { request.header("Authorization", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = ObjectMapper().readTree(body())

    @Test
    fun `every account endpoint answers nobody signed in, and a stale or another person's token changes nothing`() {
        users.save(User(email = member, authProvider = AuthProvider.GOOGLE))
        val headers = listOf(null, "Bearer not-a-token", "Bearer ${tokens.accessTokenOf(member, users)}")

        for (authorization in headers) {
            val signUp = post("/api/auth/signup", """{"name":"Jordan","email":"jordan@acme.example"}""", authorization)
            assertThat(signUp.statusCode()).describedAs("signup, $authorization").isEqualTo(403)
            assertThat(signUp.json().path("code").asText()).isEqualTo("SIGNUP_CLOSED")

            val resend = post("/api/auth/email/resend", """{"email":"resend-${UUID.randomUUID()}@acme.example"}""", authorization)
            assertThat(resend.statusCode()).describedAs("resend, $authorization").isEqualTo(202)

            val verify = post("/api/auth/email/verify", """{"token":"not-a-token","password":"long-enough-pass"}""", authorization)
            assertThat(verify.statusCode()).describedAs("verify, $authorization").isEqualTo(400)
            assertThat(verify.json().path("code").asText()).isEqualTo("TOKEN_INVALID")

            val forgot = post("/api/auth/password/forgot", """{"email":"forgot-${UUID.randomUUID()}@acme.example"}""", authorization)
            assertThat(forgot.statusCode()).describedAs("forgot, $authorization").isEqualTo(202)

            val reset = post("/api/auth/password/reset", """{"token":"not-a-token","password":"long-enough-pass"}""", authorization)
            assertThat(reset.statusCode()).describedAs("reset, $authorization").isEqualTo(400)
            assertThat(reset.json().path("code").asText()).isEqualTo("TOKEN_INVALID")
        }
    }

    @Test
    fun `a form with fields no account takes is refused naming each field, before anything else`() {
        val refused = post("/api/auth/signup", """{"name":"","email":"not-an-address"}""")
        val short = post("/api/auth/email/verify", """{"token":"not-a-token","password":"short"}""")

        assertThat(refused.statusCode()).isEqualTo(400)
        val errors = refused.json().path("errors")
        assertThat(errors.path("name").asText()).isEqualTo("Enter your name")
        assertThat(errors.path("email").asText()).isEqualTo("Enter a valid email address")
        assertThat(short.statusCode()).isEqualTo(400)
        assertThat(
            short
                .json()
                .path("errors")
                .path("password")
                .asText(),
        ).isEqualTo("At least 12 characters, at most 64")
    }

    /**
     * A name with a control character is refused by the form's check, before anything is looked up — the same
     * 400 for an address that has an account and for one that has none.
     */
    @Test
    fun `a name with a control character is refused, whether or not the address has an account`() {
        users.save(User(email = member, authProvider = AuthProvider.GOOGLE))

        for (address in listOf(member, "account-endpoints-new-${UUID.randomUUID()}@acme.example")) {
            for (name in listOf("Jordan\\u0000Ellis", "Jordan\\u0007", "Jordan\\tEllis")) {
                val refused = post("/api/auth/signup", """{"name":"$name","email":"$address"}""")

                assertThat(refused.statusCode()).describedAs("$name, $address").isEqualTo(400)
                assertThat(
                    refused
                        .json()
                        .path("errors")
                        .path("name")
                        .asText(),
                ).isEqualTo("Enter your name without control characters")
            }
        }
    }

    /**
     * An account the sign-up form made has no password until its link sets one, and a Google account has none at all: a
     * password sign-in of either is the refusal of a wrong password, word for word — never an error of its own.
     */
    @Test
    fun `a password sign-in of an account with no password is refused as a wrong password is`() {
        users.save(User(email = passwordless, authProvider = AuthProvider.LOCAL))
        users.save(User(email = withPassword, password = passwords.encode("the right password"), authProvider = AuthProvider.LOCAL))

        val none = post("/api/auth/login", """{"email":"$passwordless","password":"any password at all"}""")
        val wrong = post("/api/auth/login", """{"email":"$withPassword","password":"a wrong password"}""")

        assertThat(none.statusCode()).isEqualTo(401)
        assertThat(wrong.statusCode()).isEqualTo(401)
        assertThat(none.body()).isEqualTo(wrong.body())
    }
}
