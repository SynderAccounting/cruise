package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianAccess
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianRoute
import com.synder.cruise.sources.canonicalSourceSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

/** Jira through Atlassian: the calls go to Atlassian's API for the site, signed with the connection's token. */
class JiraClientAtlassianTest {
    private val credentials = mock(CredentialResolver::class.java)
    private val atlassian = mock(JiraAtlassianAccess::class.java)
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = mock(IntegrationHttp::class.java).also { `when`(it.restClient()).thenReturn(builder) }
    private val client = JiraClient(credentials, ObjectMapper(), http, canonicalSourceSettings(), atlassian)

    private val api = "https://api.atlassian.com/ex/jira/cloud-1"

    private fun connected() {
        `when`(atlassian.route()).thenReturn(JiraAtlassianRoute(api, "https://acme.atlassian.net", "access-1"))
        `when`(atlassian.site()).thenReturn("https://acme.atlassian.net")
    }

    @Test
    fun `a connected organization's calls go to Atlassian's API with a bearer token, its links to the site`() {
        connected()
        server
            .expect(requestTo("$api/rest/api/3/myself"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-1"))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        assertThat(client.checkHealth()).isTrue()
        assertThat(client.browseBaseUrl()).isEqualTo("https://acme.atlassian.net/browse")
        server.verify()
    }

    @Test
    fun `an attachment Jira named on the site is downloaded through Atlassian's API`() {
        connected()
        server
            .expect(requestTo("$api/rest/api/3/attachment/content/10001?redirect=false"))
            .andExpect(header("Authorization", "Bearer access-1"))
            .andRespond(withSuccess("bytes", MediaType.APPLICATION_OCTET_STREAM))

        assertThat(String(client.downloadAttachment("https://acme.atlassian.net/rest/api/3/attachment/content/10001"))).isEqualTo("bytes")
        server.verify()
    }

    @Test
    fun `an organization without the connection reaches the site with the account's token, as before`() {
        mapOf(
            IntegrationKeys.JIRA_URL to "https://acme.atlassian.net/",
            IntegrationKeys.JIRA_EMAIL to "bot@acme.example",
            IntegrationKeys.JIRA_TOKEN to "token",
        ).forEach { (key, value) ->
            `when`(credentials.resolve(key)).thenReturn(value)
            `when`(credentials.resolveOrNull(key)).thenReturn(value)
        }
        server
            .expect(requestTo("https://acme.atlassian.net/rest/api/3/myself"))
            .andExpect(header("Authorization", "Basic Ym90QGFjbWUuZXhhbXBsZTp0b2tlbg=="))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        assertThat(client.checkHealth()).isTrue()
        server.verify()
    }

    @Test
    fun `a person's own token is tested on the site, whatever the organization is connected through`() {
        connected()
        server
            .expect(requestTo("https://acme.atlassian.net/rest/api/3/myself"))
            .andExpect(header("Authorization", "Basic bWVAYWNtZS5leGFtcGxlOm1pbmU="))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        assertThat(client.checkHealthWithCredentials("me@acme.example", "mine")).isTrue()
        server.verify()
    }
}
