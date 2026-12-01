package com.synder.cruise.integration.testserver

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * What the client asks, and where, is the connection's to say: the status call goes to the path the connection names, the
 * start call to the other, and a server's number travels under the field the connection names — nothing of the three is
 * the code's. So an organization whose application answers elsewhere sets three values and changes no code, and one whose
 * values are what the code used to hold is asked exactly as before.
 */
class TestServerClientRequestsTest {
    private data class Seen(
        val method: String,
        val path: String,
        val authorization: String?,
        val body: String,
    )

    private val seen = CopyOnWriteArrayList<Seen>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange ->
                val body = exchange.requestBody.use { String(it.readAllBytes()) }
                seen += Seen(exchange.requestMethod, exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization"), body)
                when (exchange.requestURI.path) {
                    "/api/auth/login" -> exchange.answer("""{"accessToken":"fresh-token"}""")
                    "/qa/servers" -> exchange.answer("""{"available":[{"number":4},{"number":2}],"queuedForTest":[{}],"more":"read past"}""")
                    "/qa/servers/deploy" -> exchange.answer("""{"queued":true}""")
                    else -> exchange.answer("not found", 404)
                }
            }
            start()
        }

    private fun HttpExchange.answer(
        body: String,
        status: Int = 200,
    ) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private val mapper = jacksonObjectMapper()
    private val credentials = mock(CredentialResolver::class.java)

    private fun client(values: Map<String, String> = connection()): TestServerClient {
        values.forEach { (key, value) ->
            `when`(credentials.resolve(key)).thenReturn(value)
            `when`(credentials.resolveOrNull(key)).thenReturn(value)
        }
        return TestServerClient(credentials, mapper, unguardedHttp())
    }

    private fun connection() =
        mapOf(
            IntegrationKeys.TEST_SERVER_BASE_URL to "http://127.0.0.1:${server.address.port}/",
            IntegrationKeys.TEST_SERVER_EMAIL to "bot@example.com",
            IntegrationKeys.TEST_SERVER_PASSWORD to "secret",
            IntegrationKeys.TEST_SERVER_STATUS_PATH to "/qa/servers",
            IntegrationKeys.TEST_SERVER_START_PATH to "/qa/servers/deploy",
            IntegrationKeys.TEST_SERVER_NUMBER_FIELD to "serverNo",
        )

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `the status call goes to the path the connection names, signed in`() {
        val report = client().status()

        assertThat(report.available.map { it.number }).containsExactly(4, 2)
        assertThat(report.queuedForTest).hasSize(1)
        assertThat(seen.map { "${it.method} ${it.path}" }).containsExactly("POST /api/auth/login", "GET /qa/servers")
        assertThat(seen.last().authorization).isEqualTo("Bearer fresh-token")
        assertThat(mapper.readTree(seen.first().body)).isEqualTo(mapper.readTree("""{"email":"bot@example.com","password":"secret"}"""))
    }

    @Test
    fun `the start call goes to the other path, a server's number under the field the connection names`() {
        val answer = client().startTesting("ACME-33", 3)

        assertThat(answer).isEqualTo("""{"queued":true}""")
        val start = seen.single { it.path == "/qa/servers/deploy" }
        assertThat(start.method).isEqualTo("POST")
        assertThat(mapper.readTree(start.body)).isEqualTo(mapper.readTree("""{"jiraKey":"ACME-33","serverNo":3}"""))
    }

    @Test
    fun `with no server named the start call carries the issue alone`() {
        client().startTesting("ACME-33", null)

        assertThat(mapper.readTree(seen.single { it.path == "/qa/servers/deploy" }.body)).isEqualTo(mapper.readTree("""{"jiraKey":"ACME-33"}"""))
    }

    @Test
    fun `the connection is set up only with every one of its six values`() {
        assertThat(client().isConfigured()).isTrue()

        for (missing in connection().keys) {
            `when`(credentials.resolveOrNull(missing)).thenReturn(null)
            assertThat(client(connection() - missing).isConfigured()).describedAs("without $missing").isFalse()
        }
    }

    /** A token serves the credentials that signed in for it: another password for the same application and email signs in itself. */
    @Test
    fun `a kept token serves only the credentials it was signed in with`() {
        val client = client()
        client.status()
        `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_PASSWORD)).thenReturn("guess")

        client.status()

        val passwords = seen.filter { it.path == "/api/auth/login" }.map { mapper.readTree(it.body).path("password").asText() }
        assertThat(passwords).containsExactly("secret", "guess")
    }

    @Test
    fun `two organizations never share a token, even with the same credentials`() {
        val client = client()
        for (organization in listOf(UUID.randomUUID(), UUID.randomUUID())) {
            TenantContext.run(Tenant(organization, UUID.randomUUID(), "web")) { client.status() }
        }

        assertThat(seen.count { it.path == "/api/auth/login" }).isEqualTo(2)
    }
}
