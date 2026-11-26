package com.synder.cruise.integration

import com.sun.net.httpserver.HttpServer
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.GitHubRedirects
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient

/**
 * Jira, GitHub and Figma requests had no time limit at all: a server that took the connection and never answered held
 * the calling thread for good — on a phase start, that thread holds the task and a session slot too.
 */
class IntegrationHttpTest {
    private val settings = mock(DeliverySettingsResolver::class.java)

    private fun limits(
        connectSeconds: Long,
        readSeconds: Long,
    ) {
        `when`(settings.getLong(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, 10)).thenReturn(connectSeconds)
        `when`(settings.getLong(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, 120)).thenReturn(readSeconds)
    }

    private fun RestClient.read(url: String): String? =
        get()
            .uri(url)
            .retrieve()
            .body(String::class.java)

    /** A server that answers "late" after [delayMs], one request at a time. */
    private fun slowServer(delayMs: Long): HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange ->
                Thread.sleep(delayMs)
                val body = "late".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }

    @Test
    fun `a server that accepts the connection and never answers times out`() {
        limits(connectSeconds = 10, readSeconds = 1)
        SilentServer().use { server ->
            val client = unguardedHttp(settings).restClient().build()
            val started = System.nanoTime()

            assertThatThrownBy { client.read("${server.url}/rest/api/3/myself") }
                .isInstanceOf(ResourceAccessException::class.java)

            val took = Duration.ofNanos(System.nanoTime() - started)
            assertThat(took).isGreaterThanOrEqualTo(Duration.ofMillis(900)).isLessThan(Duration.ofSeconds(10))
            assertThat(server.accepted).describedAs("the connection itself was taken").isEqualTo(1)
        }
    }

    @Test
    fun `the limits are the delivery settings, 10 and 120 seconds when nothing is set`() {
        limits(connectSeconds = 3, readSeconds = 45)

        assertThat(unguardedHttp(settings).timeouts()).isEqualTo(HttpTimeouts(Duration.ofSeconds(3), Duration.ofSeconds(45)))
        assertThat(unguardedHttp().timeouts()).isEqualTo(HttpTimeouts(Duration.ofSeconds(10), Duration.ofSeconds(120)))
    }

    /** Zero would fail every request before it is sent; a negative limit is not one at all. */
    @Test
    fun `a limit of zero or less counts as unset`() {
        limits(connectSeconds = 0, readSeconds = -5)

        assertThat(unguardedHttp(settings).timeouts()).isEqualTo(HttpTimeouts(Duration.ofSeconds(10), Duration.ofSeconds(120)))
    }

    /** The clients are built once, at startup; the limits are read for each request, so an edit needs no restart. */
    @Test
    fun `a changed limit holds from the next request on`() {
        var current = HttpTimeouts(connect = Duration.ofSeconds(5), read = Duration.ofMillis(300))
        val client = RestClient.builder().requestFactory(TimeLimitedRequestFactory { current }).build()
        val server = slowServer(delayMs = 1_000)
        try {
            val url = "http://127.0.0.1:${server.address.port}/"
            assertThatThrownBy { client.read(url) }.isInstanceOf(ResourceAccessException::class.java)

            current = current.copy(read = Duration.ofSeconds(10))

            assertThat(client.read(url)).isEqualTo("late")
        } finally {
            server.stop(0)
        }
    }

    /** The retries of the Jira and GitHub clients take a timed-out request for what it is: a service that did not answer. */
    @Test
    fun `a request that timed out is retried like any other failure to reach the service`() {
        val client =
            RestClient
                .builder()
                .requestFactory(TimeLimitedRequestFactory { HttpTimeouts(Duration.ofSeconds(5), Duration.ofMillis(200)) })
                .build()
        SilentServer().use { server ->
            var attempts = 0

            assertThatThrownBy {
                RetryHelper.withRetry("Jira", maxAttempts = 3, delayMs = 1) {
                    attempts++
                    client.read(server.url)
                }
            }.isInstanceOf(ResourceAccessException::class.java)

            assertThat(attempts).isEqualTo(3)
        }
    }

    /**
     * Every request is first held to the outbound address policy: a refused address is never connected to, and
     * the refusal reaches the caller as it is.
     */
    @Test
    fun `a request the address guard refuses is never sent`() {
        val reached = AtomicInteger()
        val server =
            HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
                createContext("/") { exchange ->
                    reached.incrementAndGet()
                    exchange.sendResponseHeaders(204, -1)
                    exchange.close()
                }
                start()
            }
        val limits = HttpTimeouts(Duration.ofSeconds(10), Duration.ofSeconds(5))
        try {
            val guarded = TimeLimitedRequestFactory(guard = { uri -> throw OutboundAddressRefused("refused: $uri") }) { limits }
            val unguarded = TimeLimitedRequestFactory { limits }
            val url = "http://127.0.0.1:${server.address.port}/rest/api/3/myself"

            assertThatThrownBy {
                RestClient
                    .builder()
                    .requestFactory(guarded)
                    .build()
                    .read(url)
            }.isInstanceOf(OutboundAddressRefused::class.java)
                .hasMessage("refused: $url")
            assertThat(reached.get()).isZero()
            assertThat(
                RestClient
                    .builder()
                    .requestFactory(unguarded)
                    .build()
                    .read(url),
            ).isNull()
            assertThat(reached.get()).describedAs("the same request with no guard is made").isEqualTo(1)
        } finally {
            server.stop(0)
        }
    }

    /**
     * A same-host hop a client follows by itself — GitHub's client after a moved repository ([GitHubRedirects]) — is a new
     * request on the same factory: the guard is asked for it too, and a hop it refuses is never sent.
     */
    @Test
    fun `a redirect hop a client follows by itself is held to the address guard too`() {
        val reached = mutableListOf<String>()
        val server =
            HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
                createContext("/") { exchange ->
                    synchronized(reached) { reached += exchange.requestURI.path }
                    exchange.responseHeaders.add("Location", "/repos/acme/new")
                    exchange.sendResponseHeaders(301, -1)
                    exchange.close()
                }
                start()
            }
        val guarded = mutableListOf<String>()
        val factory =
            TimeLimitedRequestFactory(guard = { uri ->
                guarded += uri.path
                if (uri.path.endsWith("/new")) throw OutboundAddressRefused("refused: ${uri.path}")
            }) { HttpTimeouts(Duration.ofSeconds(10), Duration.ofSeconds(5)) }
        try {
            val client =
                RestClient
                    .builder()
                    .requestFactory(factory)
                    .requestInterceptor(GitHubRedirects())
                    .build()

            assertThatThrownBy { client.read("http://127.0.0.1:${server.address.port}/repos/acme/old") }
                .isInstanceOf(OutboundAddressRefused::class.java)
                .hasMessage("refused: /repos/acme/new")
            assertThat(guarded).containsExactly("/repos/acme/old", "/repos/acme/new")
            assertThat(synchronized(reached) { reached.toList() }).describedAs("the refused hop is never sent").containsExactly("/repos/acme/old")
        } finally {
            server.stop(0)
        }
    }
}
