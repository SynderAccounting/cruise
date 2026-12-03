package com.synder.cruise.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.sourceSettingsOf
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import java.io.IOException
import java.time.Duration
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpRequest
import org.springframework.http.client.ClientHttpResponse
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.ResponseCreator
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient

/**
 * One organization's Jira or GitHub that stops answering opens that organization's circuit breaker, and no other's: the
 * other organizations' calls still reach their own Jira and GitHub.
 */
class OrganizationCircuitBreakersTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
    private val acmeApi = Tenant(acme.orgId, UUID.randomUUID(), "acme-api")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex-app")

    /** As application.yml sets the integrations' breakers up, on a window small enough for a test. */
    private val config =
        CircuitBreakerConfig
            .custom()
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(80f)
            .waitDurationInOpenState(Duration.ofMinutes(10))
            .ignoreExceptions(IntegrationException::class.java)
            .build()
    private val registry =
        CircuitBreakerRegistry.ofDefaults().also { registry ->
            listOf(OrganizationCircuitBreakers.GITHUB, OrganizationCircuitBreakers.JIRA).forEach { registry.circuitBreaker(it, config) }
        }
    private val breakers = OrganizationCircuitBreakers(registry)

    private fun failing(): String = throw ResourceAccessException("I/O error: connect timed out")

    private fun failFourTimes(
        tenant: Tenant,
        call: () -> Any?,
    ) = repeat(4) { TenantContext.run(tenant) { runCatching { call() } } }

    @Test
    fun `one organization's failures open its own breaker and no other organization's`() {
        failFourTimes(acme) { breakers.call(OrganizationCircuitBreakers.GITHUB) { failing() } }

        assertThatThrownBy { TenantContext.run(acme) { breakers.call(OrganizationCircuitBreakers.GITHUB) { "sent" } } }
            .isInstanceOf(CallNotPermittedException::class.java)
        assertThat(TenantContext.run(globex) { breakers.call(OrganizationCircuitBreakers.GITHUB) { "answered" } }).isEqualTo("answered")
        assertThat(TenantContext.run(acme) { breakers.call(OrganizationCircuitBreakers.JIRA) { "answered" } })
            .describedAs("its Jira is not its GitHub")
            .isEqualTo("answered")
        assertThat(breakers.call(OrganizationCircuitBreakers.GITHUB) { "answered" }).describedAs("work for no organization").isEqualTo("answered")
    }

    @Test
    fun `the projects of one organization share its breaker`() {
        failFourTimes(acme) { breakers.call(OrganizationCircuitBreakers.GITHUB) { failing() } }

        assertThatThrownBy { TenantContext.run(acmeApi) { breakers.call(OrganizationCircuitBreakers.GITHUB) { "sent" } } }
            .isInstanceOf(CallNotPermittedException::class.java)
    }

    @Test
    fun `an organization's breaker is named after it and set up as the integration's own`() {
        val acmes = TenantContext.run(acme) { breakers.breakerOf(OrganizationCircuitBreakers.GITHUB) }

        assertThat(acmes.name).isEqualTo("github@${acme.orgId}")
        assertThat(acmes.circuitBreakerConfig).isSameAs(registry.circuitBreaker(OrganizationCircuitBreakers.GITHUB).circuitBreakerConfig)
        assertThat(TenantContext.run(Tenant.PLATFORM) { breakers.breakerOf(OrganizationCircuitBreakers.GITHUB) })
            .describedAs("the platform's own work")
            .isSameAs(registry.circuitBreaker(OrganizationCircuitBreakers.GITHUB))
    }

    // ── Through the clients ─────────────────────────────────────────────────────

    /** The example sources, each call tried once: a failure is the breaker's to count, not a retry's to repeat. */
    private val sources =
        sourceSettingsOf(
            ExampleSources.values +
                listOf(SourceSettingKeys.GIT, SourceSettingKeys.JIRA).associateWith {
                    ExampleSources.values.getValue(it).replace("\"attempts\":3", "\"attempts\":1")
                },
        )

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build()
    private val http = mock(IntegrationHttp::class.java).also { `when`(it.restClient()).thenReturn(builder) }
    private val credentials =
        mock(CredentialResolver::class.java).also {
            mapOf(
                IntegrationKeys.GITHUB_TOKEN to "ghp_token",
                IntegrationKeys.JIRA_URL to "https://jira.example",
                IntegrationKeys.JIRA_EMAIL to "bot@jira.example",
                IntegrationKeys.JIRA_TOKEN to "token",
            ).forEach { (key, value) -> `when`(it.resolve(key)).thenReturn(value) }
        }

    /** What answers a call nobody's GitHub or Jira answers: an I/O error. Counts the calls that reached it. */
    private class Unreachable : ResponseCreator {
        var reached = 0

        override fun createResponse(request: ClientHttpRequest?): ClientHttpResponse {
            reached++
            throw IOException("connect timed out")
        }
    }

    @Test
    fun `an organization whose GitHub stops answering is refused at once, and another's GitHub is still asked`() {
        val acmesGitHub = Unreachable()
        server.expect(ExpectedCount.manyTimes(), requestTo(containsString("/repos/acme/"))).andRespond(acmesGitHub)
        server
            .expect(
                ExpectedCount.manyTimes(),
                requestTo(containsString("/repos/globex/")),
            ).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON))
        val gitHub = GitHubClient(credentials, ObjectMapper(), http, sources, breakers)

        failFourTimes(acme) { gitHub.listOpenPrs("acme", "web") }

        assertThatThrownBy { TenantContext.run(acme) { gitHub.listOpenPrs("acme", "web") } }.isInstanceOf(CallNotPermittedException::class.java)
        assertThat(acmesGitHub.reached).describedAs("the refused call was not sent").isEqualTo(4)
        assertThat(TenantContext.run(globex) { gitHub.listOpenPrs("globex", "app") }).isEmpty()
    }

    @Test
    fun `an organization whose Jira stops answering is refused at once, and another's Jira is still asked`() {
        val acmesJira = Unreachable()
        server.expect(ExpectedCount.manyTimes(), requestTo(containsString("/issue/ACME-1"))).andRespond(acmesJira)
        server
            .expect(ExpectedCount.manyTimes(), requestTo(containsString("/issue/GLX-1")))
            .andRespond(withSuccess("""{"key":"GLX-1","fields":{"summary":"Export","status":{"name":"Open"}}}""", MediaType.APPLICATION_JSON))
        val jira = JiraClient(credentials, ObjectMapper(), http, sources, noAtlassian(), breakers)

        failFourTimes(acme) { jira.getIssue("ACME-1") }

        assertThatThrownBy { TenantContext.run(acme) { jira.getIssue("ACME-1") } }.isInstanceOf(CallNotPermittedException::class.java)
        assertThat(acmesJira.reached).describedAs("the refused call was not sent").isEqualTo(4)
        assertThat(TenantContext.run(globex) { jira.getIssue("GLX-1") }.summary).isEqualTo("Export")
    }
}
