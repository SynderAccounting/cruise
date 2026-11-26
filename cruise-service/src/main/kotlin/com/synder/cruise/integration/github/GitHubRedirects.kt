package com.synder.cruise.integration.github

import java.net.URI
import org.springframework.http.HttpMethod
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.support.HttpRequestWrapper

/**
 * GitHub's answer for a repository that was renamed or moved to another owner: a 301 (to a GET) or a 307 (to anything
 * else) pointing at the same resource under its new path on api.github.com. The integrations' HTTP client follows no
 * redirect — a credential must never travel on to wherever one points ([com.synder.cruise.integration.IntegrationHttp])
 * — so without this every call naming the old repository fails after a rename.
 *
 * Follows exactly GitHub's own: the same request, its headers and body included, sent again to a Location on the same
 * scheme, host and port, at most [MAX_HOPS] times. A Location anywhere else, a 301 or 302 to a method other than GET or
 * HEAD, and the redirect after the last hop come back to the caller as themselves. [moved] hears of every hop followed.
 */
internal class GitHubRedirects(
    private val moved: (from: URI, to: URI) -> Unit = { _, _ -> },
) : ClientHttpRequestInterceptor {
    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        var sent: HttpRequest = request
        var response = execution.execute(sent, body)
        repeat(MAX_HOPS) {
            val target = followable(sent, response) ?: return response
            response.close()
            moved(sent.uri, target)
            sent = sentTo(sent, target)
            response = execution.execute(sent, body)
        }
        return response
    }

    /** Where [response] sends [request] again, or null when it is no redirect of GitHub's to follow. */
    private fun followable(
        request: HttpRequest,
        response: ClientHttpResponse,
    ): URI? {
        val status = response.statusCode.value()
        if (status !in REDIRECTS) return null
        if (status in GET_ONLY && request.method != HttpMethod.GET && request.method != HttpMethod.HEAD) return null
        val location = response.headers.location ?: return null
        val target = request.uri.resolve(location)
        val from = request.uri
        return target.takeIf { it.scheme == from.scheme && it.host.equals(from.host, ignoreCase = true) && it.port == from.port }
    }

    private fun sentTo(
        request: HttpRequest,
        target: URI,
    ): HttpRequest =
        object : HttpRequestWrapper(request) {
            override fun getURI(): URI = target
        }

    companion object {
        /** A repository renamed and then moved is two hops; anything longer is a loop. */
        const val MAX_HOPS = 3
        private val REDIRECTS = setOf(301, 302, 307, 308)

        /** Redirects that, to anything but a GET or HEAD, would have to change the method: never followed with one. */
        private val GET_ONLY = setOf(301, 302)
    }
}
