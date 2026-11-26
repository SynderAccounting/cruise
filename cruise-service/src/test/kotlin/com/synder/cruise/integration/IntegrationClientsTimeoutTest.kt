package com.synder.cruise.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.sourceSettingsOf
import java.io.IOException
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpMethod
import org.springframework.http.client.ClientHttpRequest
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient

/**
 * Every RestClient of the Jira, GitHub, Figma, CircleCI and test server clients is one of [IntegrationHttp]'s, so
 * none of them can hang.
 */
class IntegrationClientsTimeoutTest {
    private val credentials = mock(CredentialResolver::class.java)
    private val mapper = ObjectMapper()
    private val sources = canonicalSourceSettings()

    /** Answers may take one second at most. */
    private fun oneSecondReads(): IntegrationHttp {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getLong(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, 10)).thenReturn(10)
        `when`(settings.getLong(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, 120)).thenReturn(1)
        return unguardedHttp(settings)
    }

    /** Takes each request, records where it was going, and sends nothing. */
    private class Recording : ClientHttpRequestFactory {
        val uris = CopyOnWriteArrayList<URI>()

        override fun createRequest(
            uri: URI,
            httpMethod: HttpMethod,
        ): ClientHttpRequest {
            uris += uri
            throw IOException("recorded, not sent")
        }
    }

    /** An [IntegrationHttp] whose clients send through [recording] — the hosts these clients call are not ours to hang. */
    private fun recordingHttp(recording: Recording): IntegrationHttp {
        val http = mock(IntegrationHttp::class.java)
        `when`(http.restClient()).thenAnswer { RestClient.builder().requestFactory(recording) }
        return http
    }

    @Test
    fun `Jira gives up on a server that never answers instead of waiting for it`() {
        SilentServer().use { server ->
            mapOf("JIRA_URL" to server.url, "JIRA_EMAIL" to "bot@example.com", "JIRA_TOKEN" to "token").forEach { (key, value) ->
                `when`(credentials.resolve(key)).thenReturn(value)
                `when`(credentials.resolveOrNull(key)).thenReturn(value)
            }
            val jira = JiraClient(credentials, mapper, oneSecondReads(), sources, noAtlassian())
            val started = System.nanoTime()

            assertThat(jira.checkHealth()).isFalse()

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
            assertThat(server.accepted).isEqualTo(1)
        }
    }

    @Test
    fun `a Figma image download gives up on a server that never answers`() {
        SilentServer().use { server ->
            val figma = FigmaClient(credentials, mapper, oneSecondReads(), sources)
            val started = System.nanoTime()

            assertThatThrownBy { figma.download("${server.url}/images/render.png") }.isInstanceOf(ResourceAccessException::class.java)

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
        }
    }

    @Test
    fun `Figma reads go out on the time-limited client too`() {
        val recording = Recording()
        `when`(credentials.resolve(IntegrationKeys.FIGMA_TOKEN)).thenReturn("token")
        `when`(credentials.resolveOrNull(IntegrationKeys.FIGMA_TOKEN)).thenReturn("token")

        assertThat(FigmaClient(credentials, mapper, recordingHttp(recording), sources).checkHealth()).isFalse()

        assertThat(recording.uris).containsExactly(URI.create("https://api.figma.com/v1/me"))
    }

    @Test
    fun `Figma reads go to the address Settings - Sources names`() {
        val recording = Recording()
        `when`(credentials.resolve(IntegrationKeys.FIGMA_TOKEN)).thenReturn("token")
        `when`(credentials.resolveOrNull(IntegrationKeys.FIGMA_TOKEN)).thenReturn("token")
        val section = ExampleSources.values.getValue(SourceSettingKeys.FIGMA)
        val elsewhere =
            sourceSettingsOf(
                ExampleSources.values + (SourceSettingKeys.FIGMA to section.replace("https://api.figma.com", "https://figma.example.com")),
            )

        assertThat(FigmaClient(credentials, mapper, recordingHttp(recording), elsewhere).checkHealth()).isFalse()

        assertThat(recording.uris).containsExactly(URI.create("https://figma.example.com/v1/me"))
    }

    @Test
    fun `every GitHub request goes out on the time-limited client`() {
        val recording = Recording()
        val github = GitHubClient(credentials, mapper, recordingHttp(recording), sources)

        assertThatThrownBy { github.userForToken("token") }.isInstanceOf(ResourceAccessException::class.java)

        assertThat(recording.uris).containsExactly(URI.create("https://api.github.com/user"))
    }

    @Test
    fun `GitHub calls go to the address Settings - Sources names`() {
        val recording = Recording()
        val section = ExampleSources.values.getValue(SourceSettingKeys.GIT)
        val enterprise =
            sourceSettingsOf(
                ExampleSources.values + (SourceSettingKeys.GIT to section.replace("https://api.github.com", "https://git.example.com/api/v3")),
            )
        val github = GitHubClient(credentials, mapper, recordingHttp(recording), enterprise)

        assertThatThrownBy { github.userForToken("token") }.isInstanceOf(ResourceAccessException::class.java)

        assertThat(recording.uris).containsExactly(URI.create("https://git.example.com/api/v3/user"))
    }

    @Test
    fun `every CircleCI request goes out on the time-limited client`() {
        val recording = Recording()
        `when`(credentials.resolve("CIRCLECI_TOKEN")).thenReturn("token")
        `when`(credentials.resolveOrNull("CIRCLECI_TOKEN")).thenReturn("token")

        assertThat(CircleCiClient(credentials, mapper, recordingHttp(recording)).checkHealth()).isFalse()

        assertThat(recording.uris).containsExactly(URI.create("https://circleci.com/api/v2/me"))
    }

    @Test
    fun `the test server application gives up on a server that never answers instead of waiting for it`() {
        SilentServer().use { server ->
            `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_BASE_URL)).thenReturn(server.url)
            `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_EMAIL)).thenReturn("bot@example.com")
            `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_PASSWORD)).thenReturn("secret")
            `when`(credentials.resolve(IntegrationKeys.TEST_SERVER_STATUS_PATH)).thenReturn("/api/servers/status")
            val client = TestServerClient(credentials, mapper, oneSecondReads())
            val started = System.nanoTime()

            assertThatThrownBy { client.status() }.isInstanceOf(ResourceAccessException::class.java)

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
            assertThat(server.accepted).isEqualTo(1)
        }
    }
}
