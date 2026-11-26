package com.synder.cruise.integration.dataapi

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.render.JsonMarkdown
import com.synder.cruise.sources.sourceSettingsOf
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** The data API's client over a real HTTP exchange: the allow list before anything is sent, the bearer token, JSON and text answers. */
class DataApiClientTest {
    /** Method, path and query, Authorization and body of every request. */
    private val arrived = CopyOnWriteArrayList<List<String?>>()

    /** The OpenAPI document the server answers: every recipe call of the seed but one. */
    private var spec =
        """
        {"paths": {
          "/api/jobs/{syncId}": {"get": {}},
          "/api/jobs/{syncId}/logs": {"get": {}},
          "/api/jobs/{syncId}/ruleExecutions": {"get": {}},
          "/api/jobs/{syncId}/cachedRecords": {"get": {}},
          "/api/importedRecords": {"get": {}},
          "/api/companies/{companyId}/account": {"get": {}},
          "/api/accounts/{orgId}": {"get": {}},
          "/api/accounts/query": {"post": {}},
          "/api/accounts/{orgId}/companies": {"get": {}},
          "/api/accounts/{orgId}/customConfigurations": {"get": {}}
        }}
        """.trimIndent()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange ->
                arrived +=
                    listOf(
                        exchange.requestMethod,
                        exchange.requestURI.toString(),
                        exchange.requestHeaders.getFirst("Authorization"),
                        exchange.requestBody.readAllBytes().decodeToString(),
                    )
                when (exchange.requestURI.path) {
                    "/api/jobs/700100200" -> exchange.answer(200, """{"id":700100200,"amount":10.50}""", "application/json")
                    "/api/accounts/query" -> exchange.answer(200, """{"content":[],"totalElements":0}""", "application/json")
                    "/api/export" -> exchange.answer(200, "id,amount\n1,10.50", "text/csv")
                    "/api/health/rules" -> exchange.answer(200, "[]", "application/json")
                    "/api/spec/openapi.json" -> exchange.answer(200, spec, "application/json")
                    else -> exchange.answer(404, """{"message":"no such job"}""", "application/json")
                }
            }
            start()
        }

    private fun HttpExchange.answer(
        status: Int,
        body: String,
        type: String,
    ) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun client(enabled: Boolean = true): DataApiClient {
        val section =
            ExampleSources.values
                .getValue(SourceSettingKeys.DATA_API)
                .replace("\"enabled\":false", "\"enabled\":$enabled")
                .replace("https://data.example.com", "http://127.0.0.1:${server.address.port}")
                .replace("\"attempts\":3", "\"attempts\":1")
        val credentials =
            Mockito.mock(
                CredentialResolver::class.java,
            ) { call -> "data-api-token".takeIf { call.getArgument<String>(0) == IntegrationKeys.DATA_API_TOKEN } }
        return DataApiClient(credentials, unguardedHttp(), sourceSettingsOf(mapOf(SourceSettingKeys.DATA_API to section)))
    }

    @Test
    fun `a GET is sent with the bearer token and its query, and answers JSON with numbers as written`() {
        val answer = client().call("GET", "/jobs/700100200", mapOf("page" to "0", "q" to "a b"))

        assertThat(answer["amount"].decimalValue().toPlainString()).isEqualTo("10.50")
        assertThat(arrived.single().take(3)).containsExactly("GET", "/api/jobs/700100200?page=0&q=a+b", "Bearer data-api-token")
    }

    @Test
    fun `a search is a POST with its body`() {
        val body = JsonMarkdown.MAPPER.readTree("""{"filter":{"ids":[300400]},"size":1}""")

        client().call("POST", "/accounts/query", body = body)

        assertThat(arrived.single()[0]).isEqualTo("POST")
        assertThat(arrived.single()[3]).isEqualTo("""{"filter":{"ids":[300400]},"size":1}""")
    }

    @Test
    fun `a call the allow list stops is refused before anything is sent`() {
        assertThatThrownBy { client().call("POST", "/jobs/1/rollback") }.hasMessageContaining("POST /jobs/1/rollback is not on the allow list")
        assertThatThrownBy { client().call("DELETE", "/jobs/1") }.hasMessageContaining("is not on the allow list")
        assertThatThrownBy { client().call("GET", "/accounts/../admin") }.hasMessageContaining("is not on the allow list")
        // An id a loose recipe let through, encoded as a recipe encodes it: its dots stay, its slashes do not.
        val id =
            org.springframework.web.util.UriUtils
                .encodePathSegment("../../admin", Charsets.UTF_8)
        assertThatThrownBy { client().call("GET", "/jobs/$id") }.hasMessageContaining("is not on the allow list")
        assertThat(arrived).isEmpty()
    }

    @Test
    fun `a text answer is kept as text, and a refusal says what the data API answered`() {
        assertThat(client().call("GET", "/export").asText()).isEqualTo("id,amount\n1,10.50")
        assertThatThrownBy { client().call("GET", "/jobs/7") }
            .isInstanceOf(IntegrationException::class.java)
            .hasMessageContaining("HTTP 404 for GET /jobs/7")
            .hasMessageContaining("no such job")
    }

    @Test
    fun `while the section is off nothing is called`() {
        assertThatThrownBy { client(enabled = false).call("GET", "/jobs/700100200") }.hasMessageContaining("the data API is off")
        assertThat(arrived).isEmpty()
    }

    @Test
    fun `the connection test names every recipe call the API's document does not have`() {
        assertThatThrownBy { client(enabled = false).check() }
            .hasMessageContaining("the API has no GET /accounts/{}/companies/{}/settings (recipe account)")
        assertThat(arrived.map { it[1] }).containsExactly("/api/health/rules", "/api/spec/openapi.json")

        spec =
            spec.replace(
                "\"/api/accounts/{orgId}/companies\": {\"get\": {}},",
                "\"/api/accounts/{orgId}/companies\": {\"get\": {}}, \"/accounts/{o}/companies/{c}/settings\": {\"get\": {}},",
            )
        client(enabled = false).check()
    }
}
