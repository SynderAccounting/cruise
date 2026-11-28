package com.synder.cruise.integration.github

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.unguardedHttp
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType

/**
 * A repository renamed or moved on GitHub answers its old path with a 301 (a GET) or a 307 (anything else) to its new
 * one on the same host. Over the integrations' real HTTP client — which follows no redirect — the GitHub client's
 * interceptor sends the same request there, credential and body included, and nothing that points anywhere else.
 */
class GitHubRedirectsTest {
    /** What reached the new path: method, Authorization and body of every request. */
    private val arrived = CopyOnWriteArrayList<Triple<String, String?, String>>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/repos/acme-org/backend/pulls/7") { exchange ->
                val status = if (exchange.requestMethod == "GET") 301 else 307
                exchange.responseHeaders.add("Location", "/repositories/42/pulls/7")
                exchange.answer(status, """{"message":"Moved Permanently"}""")
            }
            createContext("/repositories/42/pulls/7") { exchange ->
                arrived +=
                    Triple(
                        exchange.requestMethod,
                        exchange.requestHeaders.getFirst("Authorization"),
                        exchange.requestBody.readAllBytes().decodeToString(),
                    )
                exchange.answer(200, """{"number":7}""")
            }
            createContext("/repos/acme-org/away/pulls/1") { exchange ->
                // Same port, another host name: somewhere a token must not go.
                exchange.responseHeaders.add("Location", "http://localhost:${address.port}/repositories/42/pulls/7")
                exchange.answer(301, "")
            }
            createContext("/repos/acme-org/loop/pulls/1") { exchange ->
                exchange.responseHeaders.add("Location", "/repos/acme-org/loop/pulls/1")
                exchange.answer(301, "")
            }
            start()
        }

    private val hops = CopyOnWriteArrayList<Pair<URI, URI>>()

    private val client =
        unguardedHttp()
            .restClient()
            .baseUrl("http://127.0.0.1:${server.address.port}")
            .requestInterceptor(GitHubRedirects { from, to -> hops += from to to })
            .build()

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
    fun `a GET of a renamed repository is answered from its new path, with the token sent there`() {
        val body =
            client
                .get()
                .uri("/repos/acme-org/backend/pulls/7")
                .headers { it.setBearerAuth("ghp_token") }
                .retrieve()
                .body(String::class.java)

        assertThat(body).isEqualTo("""{"number":7}""")
        assertThat(arrived.single()).isEqualTo(Triple("GET", "Bearer ghp_token", ""))
        assertThat(hops.single().first.path).isEqualTo("/repos/acme-org/backend/pulls/7")
        assertThat(hops.single().second.path).isEqualTo("/repositories/42/pulls/7")
    }

    @Test
    fun `a PATCH answered with 307 is sent again with its body`() {
        val status =
            client
                .patch()
                .uri("/repos/acme-org/backend/pulls/7")
                .headers { it.setBearerAuth("ghp_token") }
                .contentType(MediaType.APPLICATION_JSON)
                .body("""{"title":"t"}""")
                .retrieve()
                .toBodilessEntity()
                .statusCode
                .value()

        assertThat(status).isEqualTo(200)
        assertThat(arrived.single()).isEqualTo(Triple("PATCH", "Bearer ghp_token", """{"title":"t"}"""))
    }

    @Test
    fun `a redirect to another host comes back as itself, and nothing reaches it`() {
        val response =
            client
                .get()
                .uri("/repos/acme-org/away/pulls/1")
                .headers { it.setBearerAuth("ghp_token") }
                .retrieve()
                .toBodilessEntity()

        assertThat(response.statusCode.value()).isEqualTo(301)
        assertThat(response.headers.getFirst(HttpHeaders.LOCATION)).startsWith("http://localhost:")
        assertThat(arrived).isEmpty()
        assertThat(hops).isEmpty()
    }

    @Test
    fun `a redirect loop stops after the last hop and comes back as the redirect it is`() {
        val status =
            client
                .get()
                .uri("/repos/acme-org/loop/pulls/1")
                .retrieve()
                .toBodilessEntity()
                .statusCode
                .value()

        assertThat(status).isEqualTo(301)
        assertThat(hops).hasSize(GitHubRedirects.MAX_HOPS)
    }
}
