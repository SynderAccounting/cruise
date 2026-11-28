package com.synder.cruise.integration

import java.net.URI
import java.net.http.HttpClient
import org.springframework.http.HttpMethod
import org.springframework.http.client.ClientHttpRequest
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.http.client.JdkClientHttpRequestFactory

/**
 * Sends each request on a JDK client under the current [timeouts], once [guard] lets its address through (a refusal it throws
 * leaves the request unmade). The client is rebuilt only when the limits change; the one replaced finishes what it is sending.
 */
internal class TimeLimitedRequestFactory(
    private val guard: (URI) -> Unit = {},
    private val timeouts: () -> HttpTimeouts,
) : ClientHttpRequestFactory {
    private class Built(
        val timeouts: HttpTimeouts,
        val factory: ClientHttpRequestFactory,
    )

    @Volatile private var built: Built? = null

    override fun createRequest(
        uri: URI,
        httpMethod: HttpMethod,
    ): ClientHttpRequest {
        guard(uri)
        return factoryFor(timeouts()).createRequest(uri, httpMethod)
    }

    private fun factoryFor(wanted: HttpTimeouts): ClientHttpRequestFactory =
        built?.takeIf { it.timeouts == wanted }?.factory
            ?: synchronized(this) {
                built?.takeIf { it.timeouts == wanted }?.factory ?: build(wanted).also { built = Built(wanted, it) }
            }

    /** The read limit covers the whole exchange: Spring's JDK request gives up on headers and body alike once it passes. */
    private fun build(limits: HttpTimeouts): ClientHttpRequestFactory =
        JdkClientHttpRequestFactory(
            HttpClient
                .newBuilder()
                .connectTimeout(limits.connect)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(),
        ).apply { setReadTimeout(limits.read) }
}
