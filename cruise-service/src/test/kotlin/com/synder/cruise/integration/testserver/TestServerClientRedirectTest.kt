package com.synder.cruise.integration.testserver

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The QA app answers an API call whose Bearer token it does not accept with a 302 to its interactive OAuth login. That
 * redirect has to come back as itself: followed, it turns into a GET of the login page that "succeeds", and an auth
 * failure reads as an answer. The client this used to build itself never followed one; the time-limited one it shares
 * with the other integrations ([IntegrationHttp]) must not either.
 */
class TestServerClientRedirectTest {
    private val loginPageVisits = AtomicInteger()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/api/auth/login") { it.answer(200, """{"accessToken":"fresh-token"}""") }
            createContext("/api/servers/status") { exchange ->
                exchange.responseHeaders.add("Location", "/oauth2/authorization/google")
                exchange.answer(302, "")
            }
            createContext("/oauth2/authorization/google") { exchange ->
                loginPageVisits.incrementAndGet()
                exchange.answer(200, "<html>Sign in with Google</html>")
            }
            start()
        }

    private fun HttpExchange.answer(
        status: Int,
        body: String,
    ) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) } else close()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `a redirect to the interactive login is reported as one, and never followed`() {
        val credentials = mock(CredentialResolver::class.java)
        `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_BASE_URL)).thenReturn("http://127.0.0.1:${server.address.port}")
        `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_EMAIL)).thenReturn("bot@example.com")
        `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_PASSWORD)).thenReturn("secret")
        `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_STATUS_PATH)).thenReturn("/api/servers/status")
        val client = TestServerClient(credentials, ObjectMapper(), unguardedHttp())

        assertThatThrownBy { client.status() }
            .isInstanceOf(IntegrationException::class.java)
            .hasMessageContaining("redirected to the interactive login (HTTP 302)")

        assertThat(loginPageVisits.get()).describedAs("the login page the 302 points at is never fetched").isZero()
    }
}
