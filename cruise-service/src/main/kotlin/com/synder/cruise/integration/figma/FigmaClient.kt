package com.synder.cruise.integration.figma

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.ConnectionTrouble
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.sources.SourceSettings
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriBuilder

private val logger = KotlinLogging.logger {}

/**
 * Read access to Figma, so a ticket that links a mock-up can hand the agent the design itself.
 *
 * A personal access token rather than OAuth, like every other integration here: the portal acts as one
 * account, not on behalf of whoever pressed the button, and a redirect flow buys nothing for a headless
 * server. The token's account has to be able to open the file — Figma answers 404, not 403, for a file
 * outside its teams, so "not found" here usually means "not shared with the portal's account".
 */
@Component
class FigmaClient(
    private val credentialResolver: CredentialResolver,
    private val objectMapper: ObjectMapper,
    private val http: IntegrationHttp,
    private val sources: SourceSettings,
) {
    companion object {
        /** Figma, as a sentence names it — and the card of its values. */
        private const val NAME = "Figma"

        /** A page, its frames and sections, and what the sections hold — the Figma API's `depth`, so protocol. */
        private const val PAGE_DEPTH = 3
    }

    // All time-limited (IntegrationHttp): a Figma that takes the connection and never answers fails the read — which
    // FigmaGate passes on at once, as it does every error that is not a 429 — and never holds the prompt build.

    /** One client per API address. The address is `sources.figma`'s: an edit holds from the next read, no restart. */
    private val apiClients = ConcurrentHashMap<String, RestClient>()

    private val imageClient: RestClient = http.restClient().build()

    /**
     * Every Tier-1 read — files, nodes, renders — goes through this gate, in the queue of the token it is made with, shared
     * by whatever phases build prompts with that token at the moment. The health check does not: `/v1/me` is budgeted apart
     * from the file endpoints, and the dashboard asks it synchronously — it must answer, not queue.
     */
    private val gate = FigmaGate(pace = { sources.figma().pace })

    private fun api(): RestClient = apiClients.computeIfAbsent(sources.figma().apiUrl) { http.restClient().baseUrl(it).build() }

    fun isConfigured(): Boolean = credentialResolver.resolveOrNull(IntegrationKeys.FIGMA_TOKEN) != null

    /**
     * Figma's connection check, as the open project uses it. Returns when Figma accepts the token; throws
     * [ConnectionCheckFailed] with why not — no token set, a token it refuses, a Figma that does not answer — in a sentence
     * that says what to do ([ConnectionTrouble]). An address Cruise does not reach is said as it is ([OutboundAddressRefused]).
     */
    fun check() {
        if (!isConfigured()) throw ConnectionCheckFailed(ConnectionTrouble.notSet(NAME, NAME, listOf("its access token")))
        try {
            get(token()) { b -> b.path("/v1/me").build() }
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: Exception) {
            throw ConnectionCheckFailed(ConnectionTrouble.of(NAME, NAME, e), e)
        }
    }

    /** Whether Figma answers ([check]), for a caller that needs no reason. */
    fun checkHealth(): Boolean =
        try {
            check()
            true
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (_: Exception) {
            false
        }

    /**
     * The subtree of each requested node, plus the file's name and version.
     *
     * The version matters as much as the content: it is what tells a cached render from a stale one, and
     * a design that changed under a task in flight from one that did not.
     */
    fun nodes(
        fileKey: String,
        nodeIds: List<String>,
    ): FigmaNodes {
        val tree =
            read { b ->
                b
                    .path("/v1/files/{key}/nodes")
                    .queryParam("ids", nodeIds.joinToString(","))
                    .queryParam("geometry", "paths")
                    .build(fileKey)
            }
        return parseNodes(tree, nodeIds)
    }

    /**
     * The file's first page, for a source collector link that names no node — read three levels deep: its frames and
     * sections and what the sections hold, without what is inside the frames (read those with [nodes]). Shallow, so a
     * huge file stays cheap; the page itself is the one node answered.
     */
    fun firstPage(fileKey: String): FigmaNodes {
        val tree = read { b -> b.path("/v1/files/{key}").queryParam("depth", PAGE_DEPTH).build(fileKey) }
        val page = tree["document"]?.get("children")?.firstOrNull()
        return FigmaNodes(
            fileName = tree["name"]?.asText(),
            version = tree["version"]?.asText(),
            nodes = listOfNotNull(page?.let { FigmaNode(id = it["id"]?.asText().orEmpty(), tree = it) }),
        )
    }

    /** The file's top-level frames, for a link that names no node — shallow, so a huge file stays cheap. */
    fun topLevelFrames(fileKey: String): FigmaNodes {
        val tree = read { b -> b.path("/v1/files/{key}").queryParam("depth", 2).build(fileKey) }
        val page = tree["document"]?.get("children")?.firstOrNull()
        val frames =
            page
                ?.get("children")
                ?.filter { it["type"]?.asText() in setOf("FRAME", "COMPONENT", "COMPONENT_SET", "SECTION") }
                .orEmpty()
        return FigmaNodes(
            fileName = tree["name"]?.asText(),
            version = tree["version"]?.asText(),
            nodes = frames.map { FigmaNode(id = it["id"]?.asText() ?: "", tree = it) }.filter { it.id.isNotEmpty() },
        )
    }

    /**
     * Renders [nodeIds] to PNG and returns node id → a temporary URL Figma put the image at.
     *
     * Rendering is the slow, rate-limited half of this API, which is why callers cache what comes back
     * rather than asking again. A node Figma could not render is simply absent from the map.
     */
    fun renderPngUrls(
        fileKey: String,
        nodeIds: List<String>,
        scale: Int = 2,
    ): Map<String, String> {
        if (nodeIds.isEmpty()) return emptyMap()
        val ids = nodeIds.take(sources.figma().render.nodesPerCall).joinToString(",")
        val tree =
            read { b ->
                b
                    .path("/v1/images/{key}")
                    .queryParam("ids", ids)
                    .queryParam("format", "png")
                    .queryParam("scale", scale)
                    .build(fileKey)
            }
        tree["err"]?.takeUnless { it.isNull }?.let {
            logger.warn { "figma: render of $fileKey returned an error: ${it.asText()}" }
            return emptyMap()
        }
        val images = tree["images"] ?: return emptyMap()
        return images
            .fields()
            .asSequence()
            .mapNotNull { (id, url) -> url?.takeUnless { it.isNull }?.asText()?.let { id to it } }
            .toMap()
    }

    /** The rendered bytes. The URL is Figma's own short-lived storage link, so it carries no token. */
    fun download(url: String): ByteArray =
        imageClient
            .get()
            .uri(url)
            .retrieve()
            .body(ByteArray::class.java) ?: ByteArray(0)

    internal fun parseNodes(
        tree: JsonNode,
        wanted: List<String>,
    ): FigmaNodes {
        val container = tree["nodes"]
        val nodes =
            wanted.mapNotNull { id ->
                val doc = container?.get(id)?.get("document") ?: return@mapNotNull null
                FigmaNode(id = id, tree = doc)
            }
        // The file name and version live beside each node in this response; any of them will do.
        val first =
            container
                ?.fields()
                ?.asSequence()
                ?.firstOrNull()
                ?.value
        return FigmaNodes(
            fileName = first?.get("name")?.asText() ?: tree["name"]?.asText(),
            version = first?.get("version")?.asText() ?: tree["version"]?.asText(),
            nodes = nodes,
        )
    }

    /** The token the work running now reads Figma with. */
    private fun token(): String = credentialResolver.resolve(IntegrationKeys.FIGMA_TOKEN)

    /**
     * One Tier-1 read in its token's turn ([FigmaGate]). The token is resolved once, before the turn: the read is sent with
     * the token it queued under, and one with no token set fails without taking a turn.
     */
    private fun read(uri: (UriBuilder) -> URI): JsonNode {
        val token = token()
        return gate.pass(token) { get(token, uri) }
    }

    /**
     * One read with [token], with the URI built rather than concatenated.
     *
     * Hand-encoding and then handing the result to RestClient encodes it twice: a node id `1:23` becomes
     * `%3A` and then `%253A`, and Figma answers "not found" for a node that is plainly there. The builder
     * expands `{key}` and the query values exactly once.
     */
    private fun get(
        token: String,
        uri: (UriBuilder) -> URI,
    ): JsonNode {
        val body =
            api()
                .get()
                .uri(uri)
                .headers { headers ->
                    headers.set("X-Figma-Token", token)
                    headers.accept = listOf(MediaType.APPLICATION_JSON)
                }.retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body ?: "{}")
    }
}
