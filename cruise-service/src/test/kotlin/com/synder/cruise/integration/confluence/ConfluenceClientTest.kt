package com.synder.cruise.integration.confluence

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.availabilityOf
import com.synder.cruise.sources.sourceSettingsOf
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** The Confluence client over a real HTTP exchange: API v2 paths, Basic auth, and a download's redirect followed bare. */
class ConfluenceClientTest {
    /** Path and query, and the Authorization header, of every request. */
    private val arrived = CopyOnWriteArrayList<Pair<String, String?>>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange ->
                arrived += exchange.requestURI.toString() to exchange.requestHeaders.getFirst("Authorization")
                when (exchange.requestURI.path) {
                    "/wiki/api/v2/pages/42" ->
                        exchange.answer(
                            200,
                            """{"id":"42","title":"Sync settings","_links":{"webui":"/spaces/ENG/pages/42"}}""",
                        )
                    "/wiki/api/v2/pages/42/attachments" -> exchange.answer(200, """{"results":[{"id":"att1","title":"flow.png"}]}""")
                    "/wiki/api/v2/pages" -> exchange.answer(200, """{"results":[]}""")
                    "/wiki/download/attachments/42/flow.png" -> {
                        exchange.responseHeaders.add("Location", "http://127.0.0.1:${address.port}/media/flow?token=signed")
                        exchange.answer(302, "")
                    }
                    "/media/flow" -> exchange.answer(200, "PNG-BYTES")
                    "/web/wiki/api/v2/spaces/7" -> exchange.answer(200, """{"id":"7","key":"ENG"}""")
                    "/api/wiki/api/v2/spaces/7" -> exchange.answer(200, """{"id":"7","key":"OPS"}""")
                    else -> exchange.answer(404, """{"message":"no such page"}""")
                }
            }
            start()
        }

    private val base = "http://127.0.0.1:${server.address.port}"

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

    private fun client(enabled: Boolean = true): ConfluenceClient {
        val section =
            ExampleSources.values
                .getValue(SourceSettingKeys.CONFLUENCE)
                .replace("\"enabled\":false", "\"enabled\":$enabled")
                .replace("\"apiUrl\":\"https://acme.atlassian.net\"", "\"apiUrl\":\"$base\"")
                .replace("\"attempts\":3", "\"attempts\":1")
        val credentials =
            Mockito.mock(CredentialResolver::class.java) { invocation ->
                when (invocation.getArgument<String>(0)) {
                    IntegrationKeys.CONFLUENCE_EMAIL -> "bot@acme.example"
                    IntegrationKeys.CONFLUENCE_TOKEN -> "secret"
                    else -> null
                }
            }
        return ConfluenceClient(credentials, ObjectMapper(), unguardedHttp(), sourceSettingsOf(mapOf(SourceSettingKeys.CONFLUENCE to section)))
    }

    @Test
    fun `a page is read through API v2 with its ADF body, as the connector's account`() {
        val page = client().page("42")

        assertThat(page["title"].asText()).isEqualTo("Sync settings")
        assertThat(arrived.single().first).isEqualTo("/wiki/api/v2/pages/42?body-format=atlas_doc_format")
        assertThat(arrived.single().second).isEqualTo(
            "Basic " +
                java.util.Base64
                    .getEncoder()
                    .encodeToString("bot@acme.example:secret".toByteArray()),
        )
    }

    @Test
    fun `a page's link is on the site people open, not the API address`() {
        val client = client()

        assertThat(client.pageUrl(client.page("42"))).isEqualTo("https://acme.atlassian.net/wiki/spaces/ENG/pages/42")
    }

    @Test
    fun `the attachments are listed up to the limit asked`() {
        val attachments = client().attachments("42", 20)

        assertThat(attachments.map { it["title"].asText() }).containsExactly("flow.png")
        assertThat(arrived.single().first).isEqualTo("/wiki/api/v2/pages/42/attachments?limit=20")
    }

    @Test
    fun `a download follows the media redirect without the account's credentials`() {
        val bytes = client().download("/download/attachments/42/flow.png") { it.readBytes().decodeToString() }

        assertThat(bytes).isEqualTo("PNG-BYTES")
        assertThat(arrived.map { it.first }).containsExactly("/wiki/download/attachments/42/flow.png", "/media/flow?token=signed")
        assertThat(arrived[0].second).startsWith("Basic ")
        assertThat(arrived[1].second).isNull()
    }

    @Test
    fun `a refusal says what Confluence answered`() {
        assertThatThrownBy { client().page("7") }
            .isInstanceOf(IntegrationException::class.java)
            .hasMessageContaining("HTTP 404")
            .hasMessageContaining("no such page")
    }

    @Test
    fun `while the section is off nothing is read, but the connection can still be tested`() {
        val off = client(enabled = false)

        assertThatThrownBy { off.page("42") }.hasMessageContaining("Confluence is off")
        off.check()
        assertThat(arrived.map { it.first }).containsExactly("/wiki/api/v2/pages?limit=1")
    }

    /** Two projects on two Confluence sites: one space id is a different space on each, so a space's key is kept per site. */
    @Test
    fun `a space's key is remembered per site`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val api = Tenant(web.orgId, UUID.randomUUID())
        val sites = mapOf(web to "$base/web", api to "$base/api")
        val repository =
            Mockito.mock(SettingsRepository::class.java) { invocation ->
                if (invocation.method.name != "findAllByKey") return@mock null
                sites
                    .filter { invocation.getArgument<String>(0) == SourceSettingKeys.CONFLUENCE }
                    .map { (tenant, site) ->
                        SettingsEntry(
                            key = SourceSettingKeys.CONFLUENCE,
                            value = sectionOn(site),
                            category = SettingsCategory.DELIVERY_SETTING,
                            orgId = tenant.orgId,
                            projectId = tenant.projectId,
                        )
                    }
            }
        val credentials = Mockito.mock(CredentialResolver::class.java) { "secret" }
        val client =
            ConfluenceClient(
                credentials,
                ObjectMapper(),
                unguardedHttp(),
                DeliverySettingsResolver(SettingsLookup(repository) { TenantContext.get() }).let {
                    SourceSettings(it, availabilityOf(it) { TenantContext.get() })
                },
            )

        assertThat(TenantContext.run(web) { client.spaceKeyOf("7") }).isEqualTo("ENG")
        assertThat(TenantContext.run(api) { client.spaceKeyOf("7") }).isEqualTo("OPS")
        assertThat(TenantContext.run(web) { client.spaceKeyOf("7") }).isEqualTo("ENG")
        assertThat(arrived.count { it.first.endsWith("/spaces/7") }).isEqualTo(2)
    }

    private fun sectionOn(apiUrl: String): String =
        ExampleSources.values
            .getValue(SourceSettingKeys.CONFLUENCE)
            .replace("\"enabled\":false", "\"enabled\":true")
            .replace("\"apiUrl\":\"https://acme.atlassian.net\"", "\"apiUrl\":\"$apiUrl\"")
            .replace("\"attempts\":3", "\"attempts\":1")
}
