package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.sourceSettingsOf
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

/** The people of an issue Cruise reads — its product owners — and the calls that find a person and make them the assignee. */
class JiraClientPeopleTest {
    private val mapper = ObjectMapper()
    private val credentials = mock(CredentialResolver::class.java)
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = mock(IntegrationHttp::class.java).also { `when`(it.restClient()).thenReturn(builder) }

    private val site = "https://acme.atlassian.net"

    @BeforeEach
    fun signedIn() {
        mapOf(
            IntegrationKeys.JIRA_URL to site,
            IntegrationKeys.JIRA_EMAIL to "bot@acme.example",
            IntegrationKeys.JIRA_TOKEN to "token",
        ).forEach { (key, value) ->
            `when`(credentials.resolve(key)).thenReturn(value)
            `when`(credentials.resolveOrNull(key)).thenReturn(value)
        }
    }

    /** A client over the example organization's sources, with [poField] as its PO field (none when null). */
    private fun client(poField: String?): JiraClient {
        val jira = mapper.readTree(ExampleSources.values.getValue(SourceSettingKeys.JIRA)) as ObjectNode
        poField?.let { (jira["fields"] as ObjectNode).put("po", it) }
        val sources = sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.JIRA to jira.toString()))
        return JiraClient(credentials, mapper, http, sources, noAtlassian())
    }

    private fun issueWith(fields: String): String =
        """{"key":"ACME-1","fields":{"summary":"Refund reason","status":{"name":"In Progress"},"issuetype":{"name":"Story"},
           "reporter":{"accountId":"acc-rep","emailAddress":"rep@acme.example"}$fields}}"""

    @Test
    fun `the issue's product owners are the people in its PO field, which the issue is read with`() {
        server
            .expect(requestTo(containsString("$site/rest/api/3/issue/ACME-1")))
            .andExpect(queryParam("fields", containsString("customfield_10009")))
            .andRespond(
                withSuccess(
                    issueWith(""","customfield_10009":[{"accountId":"acc-po","displayName":"Pat PO","emailAddress":"po@acme.example"}]"""),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val issue = client(poField = "customfield_10009").getIssue("ACME-1")

        assertThat(issue.productOwnerEmails).containsExactly("po@acme.example")
        assertThat(issue.productOwnerAccountIds).containsExactly("acc-po")
        server.verify()
    }

    @Test
    fun `an issue whose PO field is empty has no product owner, not its reporter`() {
        server
            .expect(requestTo(containsString("$site/rest/api/3/issue/ACME-1")))
            .andRespond(withSuccess(issueWith(""","customfield_10009":null"""), MediaType.APPLICATION_JSON))

        val issue = client(poField = "customfield_10009").getIssue("ACME-1")

        assertThat(issue.productOwnerEmails).isEmpty()
        assertThat(issue.productOwnerAccountIds).isEmpty()
    }

    @Test
    fun `while the organization names no PO field, the reporter is the product owner`() {
        server
            .expect(requestTo(containsString("$site/rest/api/3/issue/ACME-1")))
            .andRespond(withSuccess(issueWith(""), MediaType.APPLICATION_JSON))

        val issue = client(poField = null).getIssue("ACME-1")

        assertThat(issue.productOwnerEmails).containsExactly("rep@acme.example")
        assertThat(issue.productOwnerAccountIds).containsExactly("acc-rep")
    }

    @Test
    fun `a person is found by their email, written as Jira reads it`() {
        server
            .expect(requestTo("$site/rest/api/3/user/search?query=pat%2Bcruise%40acme.example"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """[{"accountId":"acc-other","accountType":"atlassian","emailAddress":"pat@acme.example","active":true},
                        {"accountId":"acc-pat","accountType":"atlassian","emailAddress":"Pat+Cruise@acme.example","active":true}]""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertThat(client(null).accountIdByEmail("pat+cruise@acme.example")).isEqualTo("acc-pat")
        server.verify()
    }

    @Test
    fun `with emails hidden, the one active person Jira finds is the one, and two or an app are nobody`() {
        server
            .expect(requestTo(containsString("/rest/api/3/user/search")))
            .andRespond(withSuccess("""[{"accountId":"acc-pat","accountType":"atlassian","active":true}]""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo(containsString("/rest/api/3/user/search")))
            .andRespond(
                withSuccess(
                    """[{"accountId":"acc-1","accountType":"atlassian","active":true},{"accountId":"acc-2","accountType":"atlassian","active":true}]""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        server
            .expect(requestTo(containsString("/rest/api/3/user/search")))
            .andRespond(
                withSuccess(
                    """[{"accountId":"acc-app","accountType":"app","active":true},{"accountId":"acc-gone","accountType":"atlassian","active":false}]""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val jira = client(null)
        assertThat(jira.accountIdByEmail("pat@acme.example")).isEqualTo("acc-pat")
        assertThat(jira.accountIdByEmail("pat@acme.example")).isNull()
        assertThat(jira.accountIdByEmail("pat@acme.example")).isNull()
    }

    @Test
    fun `the assignee is set by account id`() {
        server
            .expect(requestTo("$site/rest/api/3/issue/ACME-1/assignee"))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(content().json("""{"accountId":"acc-pat"}"""))
            .andRespond(withStatus(HttpStatus.NO_CONTENT))

        client(null).assign("ACME-1", "acc-pat")
        server.verify()
    }
}
