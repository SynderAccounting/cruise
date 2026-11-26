package com.synder.cruise.integration

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.sourceSettingsOf
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient

/**
 * The checks of Jira, CircleCI, Slack, Figma and the test server say why they failed, as GitHub's does. They used to answer
 * true or false: a red dot on the Dashboard and "Health check returned false" in Test connection, with nothing to read —
 * a token that expired looked the same as an address typed wrong. Every sentence is for anybody who looks at the
 * connection, so none names an address.
 */
class ConnectionChecksTest {
    /** What the stand-in answers each path with; a path it was not told about is a 404 with no body. */
    private val answers = ConcurrentHashMap<String, Pair<Int, String>>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange ->
                exchange.requestBody.use { it.readAllBytes() }
                val (status, body) = answers[exchange.requestURI.path] ?: (404 to "")
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", if (body.startsWith("<")) "text/html" else "application/json")
                exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
                exchange.close()
            }
            start()
        }

    private val here get() = "http://127.0.0.1:${server.address.port}"
    private val mapper = jacksonObjectMapper()
    private val credentials = mock(CredentialResolver::class.java)

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun set(values: Map<String, String>) =
        values.forEach { (key, value) ->
            `when`(credentials.resolve(key)).thenReturn(value)
            `when`(credentials.resolveOrNull(key)).thenReturn(value)
        }

    /** Clients whose every request goes to the stand-in, whatever host the client names: CircleCI's is not a setting. */
    private fun toTheStandIn(): IntegrationHttp {
        val http = mock(IntegrationHttp::class.java)
        val factory = SimpleClientHttpRequestFactory()
        `when`(http.restClient()).thenAnswer {
            RestClient.builder().requestFactory { uri, method ->
                factory.createRequest(URI.create(here + uri.rawPath.removePrefix("/api/v2")), method)
            }
        }
        return http
    }

    // ---------------------------------------------------------------- Jira

    private fun jira(): JiraClient = JiraClient(credentials, mapper, unguardedHttp(), canonicalSourceSettings(), noAtlassian())

    private fun jiraSet() =
        set(
            mapOf(
                IntegrationKeys.JIRA_URL to here,
                IntegrationKeys.JIRA_EMAIL to "bot@example.com",
                IntegrationKeys.JIRA_TOKEN to "a-token",
            ),
        )

    @Test
    fun `a Jira that accepts the account passes the check`() {
        jiraSet()
        answers["/rest/api/3/myself"] = 200 to """{"accountId":"1"}"""

        assertThatCode { jira().check() }.doesNotThrowAnyException()
        assertThat(jira().checkHealth()).isTrue()
    }

    @Test
    fun `a Jira that refuses the account says so, in Jira's own words, and where to save working ones`() {
        jiraSet()
        answers["/rest/api/3/myself"] = 401 to "Client must be authenticated to access this resource."

        assertThatThrownBy { jira().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("Jira refused the credentials (401: Client must be authenticated to access this resource)")
            .hasMessageContaining("Organization settings → Jira")
        assertThat(jira().checkHealth()).isFalse()
    }

    @Test
    fun `an address that is not Jira's is told apart from a refused account, and its page of HTML is not quoted`() {
        jiraSet()
        answers["/rest/api/3/myself"] = 404 to "<html><body>Not here: see https://elsewhere.example</body></html>"

        assertThatThrownBy { jira().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("Jira answered 404: the address saved in Organization settings → Jira")
            .hasMessageNotContaining("html")
            .hasMessageNotContaining("elsewhere.example")
    }

    @Test
    fun `with a value of the connection missing the check names it and calls nobody`() {
        set(mapOf(IntegrationKeys.JIRA_URL to here))
        answers["/rest/api/3/myself"] = 200 to "{}"

        assertThatThrownBy { jira().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith(
                "Jira is not connected: the account's email, the account's API token are not set. Set them in Organization settings → Jira",
            ).hasMessageEndingWith("Or connect with Atlassian on the same card.")
    }

    /** No answer at all: the sentence names no address — the Dashboard shows it to every member of the project. */
    @Test
    fun `a Jira that cannot be reached is said so, with no address in the sentence`() {
        jiraSet()
        server.stop(0)

        assertThatThrownBy { jira().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith(
                "Jira did not answer: Cruise could not reach it, or it took too long. Check its address in Organization settings → Jira",
            ).hasMessageNotContaining("127.0.0.1")
    }

    // ---------------------------------------------------------------- Jira's statuses, for the settings pages' pickers

    @Test
    fun `a project's statuses come back once Jira lists them`() {
        jiraSet()
        answers["/rest/api/3/project/ACME/statuses"] = 200 to
            """[{"name":"Task","statuses":[{"name":"To Do"},{"name":"Done"}]},{"name":"Bug","statuses":[{"name":"Done"}]}]"""

        assertThat(jira().projectStatuses("ACME")).containsExactly("Done", "To Do")
    }

    /** What a page shows under its pickers: a key Jira does not know is said by the key, with what to do. */
    @Test
    fun `a project Jira does not show its account is said so by its key`() {
        jiraSet()
        answers["/rest/api/3/project/NOPE/statuses"] = 404 to """{"errorMessages":["No project could be found with key 'NOPE'."]}"""

        assertThatThrownBy { jira().projectStatuses("NOPE") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Jira has no project NOPE that its account can see: pick one of the projects it lists, or check the key.")
    }

    @Test
    fun `credentials Jira refuses are said so when the statuses are asked for`() {
        jiraSet()
        answers["/rest/api/3/project/ACME/statuses"] = 401 to "Client must be authenticated to access this resource."

        assertThatThrownBy { jira().projectStatuses("ACME") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageStartingWith("Jira refused the credentials (401: Client must be authenticated to access this resource)")
    }

    @Test
    fun `with Jira not connected the statuses are not asked for, and the page is told what to set`() {
        set(mapOf(IntegrationKeys.JIRA_URL to here))
        answers["/rest/api/3/project/ACME/statuses"] = 200 to "[]"

        assertThatThrownBy { jira().projectStatuses("ACME") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageStartingWith("Jira is not connected: the account's email, the account's API token are not set.")
    }

    // ---------------------------------------------------------------- CircleCI

    private fun circleCi(): CircleCiClient = CircleCiClient(credentials, mapper, toTheStandIn())

    @Test
    fun `a token CircleCI refuses is said so, in CircleCI's own words`() {
        set(mapOf(IntegrationKeys.CIRCLECI_TOKEN to "a-token"))
        answers["/me"] = 401 to """{"message":"You must log in first."}"""

        assertThatThrownBy { circleCi().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("CircleCI refused the credentials (401: You must log in first)")
            .hasMessageContaining("Organization settings → CircleCI")
        assertThat(circleCi().checkHealth()).isFalse()

        answers["/me"] = 200 to """{"id":"1"}"""
        assertThatCode { circleCi().check() }.doesNotThrowAnyException()
    }

    @Test
    fun `with no CircleCI token set the check says so`() {
        assertThatThrownBy { circleCi().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("CircleCI is not connected: its API token is not set. Set it in Organization settings → CircleCI")
    }

    // ---------------------------------------------------------------- Figma

    private fun figma(): FigmaClient {
        val section = ExampleSources.values.getValue(SourceSettingKeys.FIGMA).replace("https://api.figma.com", here)
        return FigmaClient(credentials, mapper, unguardedHttp(), sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.FIGMA to section)))
    }

    @Test
    fun `a token Figma blocks is said so, in Figma's own words`() {
        set(mapOf(IntegrationKeys.FIGMA_TOKEN to "a-token"))
        answers["/v1/me"] = 403 to """{"status":403,"err":"Invalid token"}"""

        assertThatThrownBy { figma().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("Figma blocked the call (403: Invalid token)")
    }

    @Test
    fun `with no Figma token set the check says so`() {
        assertThatThrownBy { figma().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("Figma is not connected: its access token is not set.")
    }

    // ---------------------------------------------------------------- Slack

    @Test
    fun `with no Slack token set the check says so and calls nobody`() {
        assertThatThrownBy { SlackClient(credentials).check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("Slack is not connected: its bot token is not set. Set it in Organization settings → Slack")
    }

    @Test
    fun `a token Slack refuses is said so with the word Slack refused it by`() {
        assertThat(SlackClient.refused("invalid_auth"))
            .isEqualTo(
                "Slack refused the token (invalid_auth). Save a working bot token in Organization settings → Slack (or the project's settings, where it has its own).",
            )
        assertThat(SlackClient.refused(null)).startsWith("Slack refused the token. Save a working bot token")
    }

    // ---------------------------------------------------------------- the test server

    private fun testServerSet(statusPath: String = "/qa/servers") =
        set(
            mapOf(
                IntegrationKeys.TEST_SERVER_BASE_URL to "$here/",
                IntegrationKeys.TEST_SERVER_EMAIL to "bot@example.com",
                IntegrationKeys.TEST_SERVER_PASSWORD to "secret",
                IntegrationKeys.TEST_SERVER_STATUS_PATH to statusPath,
                IntegrationKeys.TEST_SERVER_START_PATH to "/qa/servers/deploy",
                IntegrationKeys.TEST_SERVER_NUMBER_FIELD to "serverNo",
            ),
        )

    private fun testServer(): TestServerClient = TestServerClient(credentials, mapper, unguardedHttp())

    @Test
    fun `a test server application that answers its status call passes the check`() {
        testServerSet()
        answers["/api/auth/login"] = 200 to """{"accessToken":"fresh"}"""
        answers["/qa/servers"] = 200 to """{"available":[{"number":4}],"queuedForTest":[]}"""

        assertThatCode { testServer().check() }.doesNotThrowAnyException()
    }

    @Test
    fun `a sign-in the application refuses is said so, with nothing of its answer`() {
        testServerSet()
        answers["/api/auth/login"] = 401 to """{"message":"Bad password for bot@example.com at $here"}"""

        assertThatThrownBy { testServer().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith(
                "The test server's application refused the sign-in (401): check the email and password in Organization settings → Test Server",
            ).hasMessageNotContaining("127.0.0.1")
            .hasMessageNotContaining("bot@example.com")
    }

    /** Seen with a made-up address on 2026-11-19: the site answered the sign-in 405, which is no judgement of a password. */
    @Test
    fun `a sign-in the address does not take is told apart from refused credentials`() {
        testServerSet()
        answers["/api/auth/login"] = 405 to ""

        assertThatThrownBy { testServer().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith(
                "The test server's application answered 405 to the sign-in: check that the app URL in Organization settings → Test Server",
            ).hasMessageNotContaining("password")
    }

    @Test
    fun `a status path that leads nowhere is said so`() {
        testServerSet(statusPath = "/nowhere")
        answers["/api/auth/login"] = 200 to """{"accessToken":"fresh"}"""

        assertThatThrownBy { testServer().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("The test server's application answered 404: check the paths in Organization settings → Test Server")
    }

    @Test
    fun `a status answer Cruise cannot read is said so`() {
        testServerSet()
        answers["/api/auth/login"] = 200 to """{"accessToken":"fresh"}"""
        answers["/qa/servers"] = 200 to "<html>a page, not a report</html>"

        assertThatThrownBy { testServer().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("The test server's application answered the status call with something Cruise cannot read")
    }

    @Test
    fun `with a value of the test server's connection missing the check says the connection is not set up`() {
        assertThatThrownBy { testServer().check() }.isInstanceOf(ConnectionCheckFailed::class.java).hasMessage(TestServerClient.NOT_SET_UP)
    }

    @Test
    fun `a test server application that cannot be reached is said so, with no address in the sentence`() {
        testServerSet()
        server.stop(0)

        assertThatThrownBy { testServer().check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("The test server's application did not answer")
            .hasMessageNotContaining("127.0.0.1")
    }

    // ---------------------------------------------------------------- the words a service said

    @Test
    fun `what a service said is quoted only when it is short, its own, and names no address`() {
        fun said(body: String) = ConnectionTrouble.answerOf(refusal(body))

        assertThat(said("""{"message":"Bad credentials."}""")).isEqualTo("Bad credentials")
        assertThat(said("""{"errorMessages":["The site is gone."],"errors":{}}""")).isEqualTo("The site is gone")
        assertThat(said("""{"message":"See https://status.example for more"}""")).describedAs("an address").isNull()
        assertThat(said("<html><body>Sign in</body></html>")).describedAs("a page").isNull()
        assertThat(said("""{"message":"${"x".repeat(400)}"}""")).describedAs("too long to be a message").isNull()
        assertThat(said("")).isNull()
        assertThat(ConnectionTrouble.answerOf(IllegalStateException("no answer at all"))).isNull()
    }

    private fun refusal(body: String): Throwable {
        answers["/refused"] = 400 to body
        return runCatching {
            RestClient
                .create()
                .get()
                .uri("$here/refused")
                .retrieve()
                .body(String::class.java)
        }.exceptionOrNull() ?: error("the stand-in answered 400, and the call did not fail")
    }
}
