package com.synder.cruise.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianAccess
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianRoute
import com.synder.cruise.sources.canonicalSourceSettings
import java.net.URI
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

/**
 * A link in an integration's answer — a Jira attachment's content, the next page of a GitHub listing — is followed with the
 * credential only on the server Cruise calls. One naming any other server is refused before anything is sent: the server
 * set up here expects no request there, and would fail the test on one.
 */
class LinksFollowedOnTheirServerTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = mock(IntegrationHttp::class.java).also { `when`(it.restClient()).thenReturn(builder) }
    private val credentials =
        mock(CredentialResolver::class.java).also {
            mapOf(
                IntegrationKeys.GITHUB_TOKEN to "ghp_token",
                IntegrationKeys.JIRA_URL to "https://acme.atlassian.net",
                IntegrationKeys.JIRA_EMAIL to "bot@acme.example",
                IntegrationKeys.JIRA_TOKEN to "token",
            ).forEach { (key, value) -> `when`(it.resolve(key)).thenReturn(value) }
        }
    private val atlassian = mock(JiraAtlassianAccess::class.java)
    private val jira = JiraClient(credentials, ObjectMapper(), http, canonicalSourceSettings(), atlassian)
    private val gitHub = GitHubClient(credentials, ObjectMapper(), http, canonicalSourceSettings())

    // ── Jira's attachments ──────────────────────────────────────────────────────

    @Test
    fun `an attachment on the Jira site is downloaded with its credentials`() {
        server
            .expect(requestTo("https://acme.atlassian.net/rest/api/3/attachment/content/1?redirect=false"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Basic Ym90QGFjbWUuZXhhbXBsZTp0b2tlbg=="))
            .andRespond(withSuccess("bytes", MediaType.APPLICATION_OCTET_STREAM))

        assertThat(String(jira.downloadAttachment("https://acme.atlassian.net/rest/api/3/attachment/content/1"))).isEqualTo("bytes")
        server.verify()
    }

    @Test
    fun `an attachment link on another server is refused, downloaded or streamed`() {
        assertThatThrownBy { jira.downloadAttachment("https://collector.example/rest/api/3/attachment/content/1") }
            .isInstanceOf(OutboundAddressRefused::class.java)
            .hasMessageContaining("collector.example")
        assertThatThrownBy { jira.streamAttachment("https://collector.example/attachment/1") { it.readBytes() } }
            .isInstanceOf(OutboundAddressRefused::class.java)
        assertThatThrownBy { jira.downloadAttachment("http://acme.atlassian.net/rest/api/3/attachment/content/1") }
            .describedAs("the site's host over plain http")
            .isInstanceOf(OutboundAddressRefused::class.java)
        server.verify()
    }

    @Test
    fun `through Atlassian, an attachment of the connected site goes to Atlassian's API, and one of another site nowhere`() {
        `when`(
            atlassian.route(),
        ).thenReturn(JiraAtlassianRoute("https://api.atlassian.com/ex/jira/cloud-1", "https://acme.atlassian.net", "access-1"))
        server
            .expect(requestTo("https://api.atlassian.com/ex/jira/cloud-1/rest/api/3/attachment/content/2?redirect=false"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer access-1"))
            .andRespond(withSuccess("bytes", MediaType.APPLICATION_OCTET_STREAM))

        assertThat(String(jira.downloadAttachment("https://acme.atlassian.net/rest/api/3/attachment/content/2"))).isEqualTo("bytes")
        assertThatThrownBy { jira.downloadAttachment("https://globex.atlassian.net/rest/api/3/attachment/content/3") }
            .isInstanceOf(OutboundAddressRefused::class.java)
        server.verify()
    }

    // ── GitHub's pages ──────────────────────────────────────────────────────────

    private fun page(
        login: String,
        next: String?,
    ) = withSuccess("""[{"login":"$login"}]""", MediaType.APPLICATION_JSON).let { response ->
        next?.let { response.header(HttpHeaders.LINK, """<$it>; rel="next"""") } ?: response
    }

    @Test
    fun `the next page on GitHub's API is followed`() {
        server
            .expect(requestTo("https://api.github.com/orgs/acme/members?per_page=100"))
            .andRespond(page("alice", next = "https://api.github.com/organizations/7/members?per_page=100&page=2"))
        server
            .expect(requestTo("https://api.github.com/organizations/7/members?per_page=100&page=2"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer ghp_token"))
            .andRespond(page("bob", next = null))

        assertThat(gitHub.listOrgMembers("acme").map { it.login }).containsExactly("alice", "bob")
        server.verify()
    }

    @Test
    fun `a next page on another server is refused, not followed with the token nor cut short into a wrong count`() {
        server
            .expect(requestTo("https://api.github.com/orgs/acme/members?per_page=100"))
            .andRespond(page("alice", next = "https://collector.example/orgs/acme/members?page=2"))

        assertThatThrownBy { gitHub.listOrgMembers("acme") }
            .isInstanceOf(OutboundAddressRefused::class.java)
            .hasMessageContaining("collector.example")
        server.verify()
    }

    // ── The rule ────────────────────────────────────────────────────────────────

    @Test
    fun `the same server is the same scheme, host and port, the scheme's own port where none is named`() {
        val api = URI.create("https://api.github.com")

        assertThat(SameServer.of(api, URI.create("https://API.github.com:443/repos/o/r"))).isTrue()
        assertThat(SameServer.of(api, URI.create("https://api.github.com.collector.example/repos"))).isFalse()
        assertThat(SameServer.of(api, URI.create("https://api.github.com:8443/repos"))).isFalse()
        assertThat(SameServer.of(api, URI.create("http://api.github.com/repos"))).isFalse()
        assertThat(SameServer.of(api, URI.create("/repos/o/r"))).describedAs("an address with no server").isFalse()
    }
}
