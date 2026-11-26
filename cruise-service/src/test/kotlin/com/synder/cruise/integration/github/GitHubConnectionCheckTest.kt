package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.sourceSettingsOf
import java.net.InetAddress
import java.net.InetSocketAddress
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * GitHub's connection check says why it failed. It used to answer true or false, so a token GitHub no longer accepts — one
 * regenerated there to copy it into a second organization, say — showed as a red dot on the Dashboard and "Health check
 * returned false" in Test connection, beside a card that said Connected because a value was saved.
 */
class GitHubConnectionCheckTest {
    /** What the stand-in GitHub answers `GET /rate_limit` with. */
    private var answer: Pair<Int, String> = 200 to """{"resources": {}}"""

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/rate_limit") { exchange ->
                val bytes = answer.second.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(answer.first, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

    private val credentials = mock(CredentialResolver::class.java)

    private val gitHub =
        GitHubClient(
            credentials,
            ObjectMapper(),
            unguardedHttp(),
            sourceSettingsOf(
                ExampleSources.values +
                    (
                        SourceSettingKeys.GIT to
                            ExampleSources.values
                                .getValue(SourceSettingKeys.GIT)
                                .replace("https://api.github.com", "http://127.0.0.1:${server.address.port}")
                    ),
            ),
        )

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun tokenSet() {
        `when`(credentials.resolve(IntegrationKeys.GITHUB_TOKEN)).thenReturn("a-token")
    }

    @Test
    fun `a token GitHub accepts passes the check`() {
        tokenSet()

        assertThatCode { gitHub.check() }.doesNotThrowAnyException()
        assertThat(gitHub.checkHealth()).isTrue()
    }

    @Test
    fun `a token GitHub refuses is said to be dead, with GitHub's own words and where to save a new one`() {
        tokenSet()
        answer = 401 to """{"message": "Bad credentials", "documentation_url": "https://docs.github.com/rest"}"""

        assertThatThrownBy { gitHub.check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("GitHub refused the token (401: Bad credentials): it was revoked, has expired, or was regenerated on GitHub")
            .hasMessageContaining("Organization settings → GitHub")
        assertThat(gitHub.checkHealth()).isFalse()
    }

    @Test
    fun `a token GitHub knows and blocks is told apart from a dead one`() {
        tokenSet()
        answer = 403 to """{"message": "Resource protected by organization SAML enforcement."}"""

        assertThatThrownBy { gitHub.check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("GitHub blocked the call (403: Resource protected by organization SAML enforcement.)")
    }

    @Test
    fun `with no token set the check says so and calls nobody`() {
        `when`(
            credentials.resolve(IntegrationKeys.GITHUB_TOKEN),
        ).thenThrow(IntegrationException("CredentialResolver", "Settings key 'GITHUB_TOKEN' not found"))
        answer = 500 to "{}"

        assertThatThrownBy { gitHub.check() }.isInstanceOf(ConnectionCheckFailed::class.java).hasMessage(GitHubAuthTrouble.NO_PORTAL_TOKEN)
    }

    /** No answer at all: the sentence names no address — the Dashboard shows it to every member of the project. */
    @Test
    fun `a GitHub that cannot be reached is said so, with no address in the sentence`() {
        tokenSet()
        server.stop(0)

        assertThatThrownBy { gitHub.check() }
            .isInstanceOf(ConnectionCheckFailed::class.java)
            .hasMessageStartingWith("GitHub did not answer")
            .hasMessageNotContaining("127.0.0.1")
    }

    @Test
    fun `any other answer is given as it came`() {
        tokenSet()
        answer = 500 to """{"message": "Server Error"}"""

        assertThatThrownBy { gitHub.check() }.isInstanceOf(ConnectionCheckFailed::class.java).hasMessage("GitHub answered 500: Server Error.")
    }
}
