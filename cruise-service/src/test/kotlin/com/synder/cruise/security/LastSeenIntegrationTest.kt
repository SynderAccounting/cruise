package com.synder.cruise.security

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.RefreshSessionsService
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles

/**
 * "Last active": an account is stamped where its tokens are issued — a password sign-in, a refresh — and at
 * most once an hour. The context is PasswordSignInIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class LastSeenIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var refreshSessionsService: RefreshSessionsService

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var dataSource: DataSource

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val kate = "last-seen-kate-${UUID.randomUUID().toString().take(8)}@acme.example"

    @AfterEach
    fun tearDown() {
        users.findByEmail(kate)?.let(users::delete)
    }

    @Test
    fun `a sign-in stamps the account, a second within the hour does not, and a refresh after it does`() {
        users.save(
            User(
                email = kate,
                password = passwords.encode("kate's own password"),
                authProvider = AuthProvider.LOCAL,
                emailVerifiedAt = Instant.now(),
            ),
        )
        assertThat(lastSeen()).isNull()

        assertThat(post("/api/auth/login", mapOf("email" to kate, "password" to "kate's own password"))).isEqualTo(200)
        val first = lastSeen()
        assertThat(first).isNotNull()
        jdbc.update("UPDATE users SET last_seen_at = last_seen_at - interval '10 minutes' WHERE email = ?", kate)
        val earlier = lastSeen()

        assertThat(post("/api/auth/login", mapOf("email" to kate, "password" to "kate's own password"))).isEqualTo(200)
        assertThat(lastSeen()).describedAs("within the hour: not stamped again").isEqualTo(earlier)

        jdbc.update("UPDATE users SET last_seen_at = last_seen_at - interval '2 hours' WHERE email = ?", kate)
        val stale = lastSeen()!!
        assertThat(
            post("/api/auth/refresh", mapOf("refreshToken" to refreshSessionsService.signIn(kate, users.credentialsVersionOf(kate)))),
        ).isEqualTo(200)
        assertThat(lastSeen()).isAfter(stale)
        assertThat(users.findByEmail(kate)!!.lastSeenAt).isNotNull()
    }

    private fun lastSeen(): Instant? = jdbc.queryForObject("SELECT last_seen_at FROM users WHERE email = ?", Timestamp::class.java, kate)?.toInstant()

    private fun post(
        path: String,
        body: Map<String, String>,
    ): Int =
        http
            .send(
                HttpRequest
                    .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            ).statusCode()
}
