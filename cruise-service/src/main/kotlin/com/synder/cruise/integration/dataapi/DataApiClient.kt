package com.synder.cruise.integration.dataapi

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.TextNode
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.RetryHelper
import com.synder.cruise.sources.DataApiSourceConfig
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.render.JsonMarkdown
import java.net.URI
import java.net.URLEncoder
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException

/**
 * Reads the organization's data API, an HTTP + JSON API — only what `sources.data-api` allows: a call the allow list does
 * not let through is refused before anything is sent, and only GET and POST exist. As `DATA_API_TOKEN`, a bearer token; a
 * 429 or a 5xx is tried again by the section's retry policy. While the section is off, every call is refused.
 */
@Component
class DataApiClient(
    private val credentials: CredentialResolver,
    http: IntegrationHttp,
    private val sources: SourceSettings,
) {
    private val restClient: RestClient = http.restClient().build()

    /**
     * [method] [path] — a path relative to the API address, its values already encoded — with [query] and, for a POST,
     * [body]. The answer as JSON, numbers as written; an answer that is not JSON, like a CSV export, as one string.
     */
    fun call(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonNode? = null,
    ): JsonNode = call(on(), method, path, query, body)

    /** Where the calls go, for the line a source's file opens with. */
    fun apiUrl(): String = on().apiUrl

    /**
     * Proves the token reads the API — the section's `check` call — and, when it names a `spec`, that every call of every
     * recipe is one the API's OpenAPI document has. Throws, saying what is wrong, when it is not so.
     */
    fun check() {
        val section = sources.dataApiSection() ?: throw refused("sources.data-api is blank")
        call(section, "GET", section.check, emptyMap(), null)
        val spec = section.spec ?: return
        val missing = DataApiSpec.missing(call(section, "GET", spec, emptyMap(), null), section)
        if (missing.isNotEmpty()) throw refused("the API has no ${missing.joinToString("; ")} — fix the recipe or the allow list")
    }

    private fun call(
        config: DataApiSourceConfig,
        method: String,
        path: String,
        query: Map<String, String>,
        body: JsonNode?,
    ): JsonNode {
        if (!config.allow.permits(method, path)) throw refused("$method $path is not on the allow list of sources.data-api")
        if (body != null && method != "POST") throw refused("a body goes with a POST only")
        val search = query.entries.joinToString("&") { (key, value) -> "${encoded(key)}=${encoded(value)}" }
        val uri = URI.create(config.apiUrl + path + if (search.isEmpty()) "" else "?$search")
        return RetryHelper.withRetry(SERVICE, config.retry.attempts, config.retry.delayMs) {
            val answer =
                try {
                    restClient
                        .method(HttpMethod.valueOf(method))
                        .uri(uri)
                        .headers { headers ->
                            headers.setBearerAuth(credentials.resolve(IntegrationKeys.DATA_API_TOKEN))
                            headers.accept = listOf(MediaType.APPLICATION_JSON, MediaType.ALL)
                        }.apply { if (body != null) contentType(MediaType.APPLICATION_JSON).body(body.toString()) }
                        .retrieve()
                        .toEntity(String::class.java)
                } catch (e: RestClientResponseException) {
                    throw IntegrationException(
                        SERVICE,
                        "HTTP ${e.statusCode.value()} for $method $path: ${e.responseBodyAsString.take(MAX_SAID)}",
                        e,
                    )
                }
            val text = answer.body.orEmpty()
            val json = answer.headers.contentType?.let { it.isCompatibleWith(MediaType.APPLICATION_JSON) || it.subtype.endsWith("+json") } ?: true
            if (json && text.isNotBlank()) {
                runCatching { JsonMarkdown.MAPPER.readTree(text) }.getOrElse { TextNode(text) }
            } else {
                TextNode(text)
            }
        }
    }

    private fun on(): DataApiSourceConfig = sources.dataApi() ?: throw refused("the data API is off: sources.data-api is not enabled")

    private fun refused(message: String) = IntegrationException(SERVICE, message)

    private fun encoded(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

    companion object {
        private const val SERVICE = "Data API"
        private const val MAX_SAID = 300
    }
}
