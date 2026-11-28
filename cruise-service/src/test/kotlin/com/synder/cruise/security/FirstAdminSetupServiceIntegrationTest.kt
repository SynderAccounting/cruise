package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.FirstAdminSetupService
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The setup page's endpoints over HTTP, on an installation that has an account — every stand: nothing is offered, and a
 * request is refused with 409 whatever it sends, before it is read; no account is made. The making itself is
 * [com.synder.cruise.security.service.FirstAdminSetupServiceTest]'s, and the lock it takes is checked here against PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class FirstAdminSetupServiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val http = HttpClient.newHttpClient()
    private val tag = UUID.randomUUID().toString().take(8)
    private val existing = "existing-$tag@acme.example"
    private val intruder = "intruder-$tag@acme.example"

    @BeforeEach
    fun anAccountExists() {
        users.saveAndFlush(User(email = existing, authProvider = AuthProvider.LOCAL))
    }

    @AfterEach
    fun forget() {
        listOf(existing, intruder).forEach { email -> users.findAllByEmailInAnyCase(email).forEach(users::delete) }
    }

    @Test
    fun `with an account the setup is not offered`() {
        val response = call("GET", null)

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(json(response).path("needed").asBoolean(true)).isFalse()
    }

    @Test
    fun `with an account a request is refused with 409 whatever it sends, and no account is made`() {
        val response = call("POST", """{"code":"ABCD-EFGH-JKMN","email":"$intruder","password":"a-long-enough-password"}""")

        assertThat(response.statusCode()).isEqualTo(409)
        assertThat(json(response).path("code").asText()).isEqualTo(FirstAdminSetupService.SETUP_DONE)
        assertThat(json(response).path("message").asText()).contains("sign in")
        assertThat(users.findAllByEmailInAnyCase(intruder)).isEmpty()
    }

    @Test
    fun `a request without a code is refused as a bad request, and no account is made`() {
        val noCode = call("POST", """{"email":"$intruder","password":"a-long-enough-password"}""")

        assertThat(noCode.statusCode()).describedAs("refused as a bad request").isEqualTo(400)
        assertThat(users.findAllByEmailInAnyCase(intruder)).isEmpty()
    }

    /** The lock the making takes is one PostgreSQL takes inside a transaction, and the count under it reads the table. */
    @Test
    fun `the lock of the accounts' table holds in a transaction`() {
        val counted =
            TransactionTemplate(transactionManager).execute {
                JdbcTemplate(dataSource).execute(FirstAdminSetupService.LOCK_ACCOUNTS)
                users.count()
            }

        assertThat(counted).isPositive()
    }

    private fun call(
        method: String,
        body: String?,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}/api/auth/first-admin"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer not-a-token")
                .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
                .build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun json(response: HttpResponse<String>): JsonNode = ObjectMapper().readTree(response.body())
}
