package com.synder.cruise.security

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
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
 * Over HTTP: `POST /api/auth/login` answers an unknown address, a wrong password, an account with no
 * password and a disabled account the same — status and body — so the answer tells nobody which addresses have accounts,
 * or what kind. Before, it already answered a disabled account as a wrong password; only its timing told them apart.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class PasswordSignInIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var passwords: PasswordEncoder

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val tag = UUID.randomUUID().toString().take(8)
    private val kate = "sign-in-kate-$tag@acme.example"
    private val google = "sign-in-google-$tag@acme.example"
    private val off = "sign-in-off-$tag@acme.example"
    private val nobody = "sign-in-nobody-$tag@acme.example"

    @AfterEach
    fun tearDown() {
        listOf(kate, google, off).forEach { email -> users.findByEmail(email)?.let(users::delete) }
    }

    private fun account(
        email: String,
        password: String?,
        enabled: Boolean = true,
    ) = users.save(
        User(
            email = email,
            password = password?.let(passwords::encode),
            enabled = enabled,
            authProvider = if (password == null) AuthProvider.GOOGLE else AuthProvider.LOCAL,
            emailVerifiedAt = Instant.now(),
        ),
    )

    /** The answer to a password sign-in of [email] with [password]: its status and body. */
    private fun login(
        email: String,
        password: String,
    ): Pair<Int, String> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}/api/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(mapOf("email" to email, "password" to password))))
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        return response.statusCode() to response.body()
    }

    @Test
    fun `an unknown address, a wrong password, an account with no password and a disabled account get the same answer`() {
        account(kate, "kate's own password")
        account(google, password = null)
        account(off, "off's own password", enabled = false)

        val answers =
            mapOf(
                "an unknown address" to login(nobody, "a guess at it"),
                "a wrong password" to login(kate, "a guess at it"),
                "an account with no password" to login(google, "a guess at it"),
                "a disabled account, a wrong password" to login(off, "a guess at it"),
                "a disabled account, its own password" to login(off, "off's own password"),
            )

        assertThat(answers.values.toSet()).describedAs(answers.toString()).hasSize(1)
        assertThat(answers.values.first().first).isEqualTo(401)
        assertThat(login(kate, "kate's own password").first).isEqualTo(200)
    }
}
