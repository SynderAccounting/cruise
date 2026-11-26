package com.synder.cruise.integration.confluence

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.RetryHelper
import com.synder.cruise.sources.ConfluenceSourceConfig
import com.synder.cruise.sources.SourceSettings
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException

/**
 * Reads Confluence Cloud pages — GETs only, through API v2: a page with its body in Atlassian's document format, its
 * attachments, an attachment's bytes. As the account `CONFLUENCE_EMAIL` with `CONFLUENCE_TOKEN`, at the address
 * `sources.confluence` names; while that section is off, every read is refused.
 */
@Component
class ConfluenceClient(
    private val credentials: CredentialResolver,
    private val mapper: ObjectMapper,
    http: IntegrationHttp,
    private val sources: SourceSettings,
) {
    private val restClient: RestClient = http.restClient().build()

    /** Site and space id → the space's key: a space keeps its key, and every page of it asks. Per site: a project may read another Confluence. */
    private val spaceKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The page [id], its body in Atlassian's document format — the ADF Jira uses. */
    fun page(id: String): JsonNode = json(on(), "/wiki/api/v2/pages/${encoded(id)}?body-format=atlas_doc_format")

    /** The page's attachments, the first [limit] of them, in Confluence's order. */
    fun attachments(
        id: String,
        limit: Int,
    ): List<JsonNode> = json(on(), "/wiki/api/v2/pages/${encoded(id)}/attachments?limit=$limit").path("results").toList()

    /**
     * An attachment's bytes, handed to [consume] as they arrive. Its `downloadLink` is relative to the wiki; Confluence
     * answers it with a redirect to its media service, whose address carries its own token — followed with no
     * credentials, at most [MAX_HOPS] times.
     */
    fun <T> download(
        downloadLink: String,
        consume: (InputStream) -> T,
    ): T {
        var target = URI.create(on().apiUrl + "/wiki" + downloadLink)
        var authorized = true
        repeat(MAX_HOPS + 1) {
            val hop =
                restClient
                    .get()
                    .uri(target)
                    .headers { if (authorized) authorize(it) }
                    .exchange { _, response ->
                        val status = response.statusCode.value()
                        when {
                            status in REDIRECTS ->
                                Hop.Moved(target.resolve(response.headers.location ?: throw refused("a redirect without a Location")))
                            response.statusCode.isError -> throw refused("the download answered $status")
                            else -> Hop.Done(consume(response.body))
                        }
                    } ?: throw refused("the download answered nothing")
            when (hop) {
                is Hop.Done -> return hop.value
                is Hop.Moved -> {
                    if (hop.to.scheme !in HTTP) throw refused("a redirect to ${hop.to.scheme}")
                    target = hop.to
                    authorized = false
                }
            }
        }
        throw refused("more than $MAX_HOPS redirects")
    }

    /**
     * What the content [id] of [type] — a page, a folder, a whiteboard, a database, an embed — sits under: its parent's id
     * and type, or null at the top of its space. A type the portal does not know is refused.
     */
    fun parentOf(
        type: String,
        id: String,
    ): Pair<String, String>? {
        val path = CONTENT_PATHS[type] ?: throw refused("Confluence names a parent of type $type, which the portal cannot follow")
        return parentIn(json(on(), "/wiki/api/v2/$path/${encoded(id)}"))
    }

    /** The key of the space [spaceId] — what a page says it is in is the space's id, an exclusion names its key. */
    fun spaceKeyOf(spaceId: String): String {
        val site = on()
        val known = "${site.apiUrl}|$spaceId"
        return spaceKeys[known]
            ?: json(site, "/wiki/api/v2/spaces/${encoded(spaceId)}")
                .path("key")
                .textValue()
                ?.takeIf { it.isNotBlank() }
                ?.also { spaceKeys[known] = it }
            ?: throw refused("Confluence gave no key for space $spaceId")
    }

    /** Where a person reads [page]: the site, not the API address. */
    fun pageUrl(page: JsonNode): String {
        val webui = page.path("_links").path("webui").textValue() ?: "/pages/viewpage.action?pageId=${page.path("id").asText()}"
        return on().siteUrl + "/wiki" + webui
    }

    /** Proves the account reads pages: the cheapest call `read:page:confluence` covers. Throws, saying why, when it cannot. */
    fun check() {
        val section = sources.confluenceSection() ?: throw refused("sources.confluence is blank")
        json(section, "/wiki/api/v2/pages?limit=1")
    }

    private fun json(
        config: ConfluenceSourceConfig,
        path: String,
    ): JsonNode =
        RetryHelper.withRetry("Confluence", config.retry.attempts, config.retry.delayMs) {
            val body =
                try {
                    restClient
                        .get()
                        .uri(URI.create(config.apiUrl + path))
                        .headers(::authorize)
                        .retrieve()
                        .body(String::class.java)
                } catch (e: RestClientResponseException) {
                    throw IntegrationException("Confluence", "HTTP ${e.statusCode.value()}: ${e.responseBodyAsString.take(MAX_SAID)}", e)
                }
            mapper.readTree(body.orEmpty().ifBlank { "{}" })
        }

    private fun authorize(headers: HttpHeaders) {
        headers.setBasicAuth(credentials.resolve(IntegrationKeys.CONFLUENCE_EMAIL), credentials.resolve(IntegrationKeys.CONFLUENCE_TOKEN))
        headers.accept = listOf(MediaType.APPLICATION_JSON, MediaType.ALL)
    }

    private fun on(): ConfluenceSourceConfig = sources.confluence() ?: throw refused("Confluence is off: sources.confluence is not enabled")

    private fun refused(message: String) = IntegrationException("Confluence", message)

    private fun encoded(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

    /** One request of a download: the bytes, or where they moved. */
    private sealed interface Hop<out T> {
        data class Done<T>(
            val value: T,
        ) : Hop<T>

        data class Moved(
            val to: URI,
        ) : Hop<Nothing>
    }

    companion object {
        /** The parent a page or any other content says it sits under — its id and its type — or null at the top of its space. */
        fun parentIn(content: JsonNode): Pair<String, String>? {
            val parent =
                content
                    .path("parentId")
                    .takeUnless { it.isMissingNode || it.isNull }
                    ?.asText()
                    ?.takeIf { it.isNotBlank() }
            return parent?.let { it to content.path("parentType").asText("page") }
        }

        /** API v2's path for each type of content a parent may be. */
        private val CONTENT_PATHS =
            mapOf("page" to "pages", "folder" to "folders", "whiteboard" to "whiteboards", "database" to "databases", "embed" to "embeds")

        private const val MAX_HOPS = 3
        private const val MAX_SAID = 300
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val HTTP = setOf("http", "https")
    }
}
