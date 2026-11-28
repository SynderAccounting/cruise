package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.security.SignInProviderProperties
import com.synder.cruise.security.SignInProviderProperties.ProviderClient
import java.net.URI
import java.net.URLDecoder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.util.UriComponentsBuilder

class JiraAtlassianOAuthTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = mock(IntegrationHttp::class.java).also { `when`(it.restClient()).thenReturn(builder) }
    private val signIn =
        SignInProviderProperties(
            atlassian =
                ProviderClient(
                    clientId = "client-1",
                    clientSecret = "secret-1",
                    authorizationUri = "https://auth.atlassian.com/authorize",
                    tokenUri = "https://auth.atlassian.com/oauth/token",
                    userInfoUri = "https://api.atlassian.com/me",
                    authorizationParameters = mapOf("audience" to "api.atlassian.com", "prompt" to "consent"),
                ),
        )
    private val properties =
        JiraAtlassianProperties(
            scopes = "read:jira-work offline_access",
            resourcesUri = "https://api.atlassian.com/oauth/token/accessible-resources",
            apiBaseUri = "https://api.atlassian.com/ex/jira/",
        )
    private val oauth = JiraAtlassianOAuth(signIn, properties, ObjectMapper(), http, "https://cruise.example.com/")

    @Test
    fun `the authorization address asks for the Jira scopes and comes back to the sign-in's callback`() {
        val query = UriComponentsBuilder.fromUri(URI.create(oauth.authorizeUrl("jira-connect.abc"))).build().queryParams

        assertThat(query.toSingleValueMap().mapValues { URLDecoder.decode(it.value, Charsets.UTF_8) })
            .containsEntry("audience", "api.atlassian.com")
            .containsEntry("prompt", "consent")
            .containsEntry("client_id", "client-1")
            .containsEntry("scope", "read:jira-work offline_access")
            .containsEntry("redirect_uri", "https://cruise.example.com/login/oauth2/code/atlassian")
            .containsEntry("state", "jira-connect.abc")
            .containsEntry("response_type", "code")
        assertThat(oauth.apiBase("cloud-1")).isEqualTo("https://api.atlassian.com/ex/jira/cloud-1")
        assertThat(oauth.available).isTrue()
    }

    @Test
    fun `a code is exchanged with the client's id and secret in the body`() {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add("grant_type", "authorization_code")
                add("code", "code-1")
                add("redirect_uri", "https://cruise.example.com/login/oauth2/code/atlassian")
                add("client_id", "client-1")
                add("client_secret", "secret-1")
            }
        server
            .expect(requestTo("https://auth.atlassian.com/oauth/token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().formData(form))
            .andRespond(withSuccess("""{"access_token":"a1","refresh_token":"r1","expires_in":3600}""", MediaType.APPLICATION_JSON))

        val tokens = oauth.exchange("code-1")

        assertThat(tokens.accessToken).isEqualTo("a1")
        assertThat(tokens.refreshToken).isEqualTo("r1")
        assertThat(tokens.expiresInSeconds).isEqualTo(3600)
        assertThat(tokens.toString()).doesNotContain("a1").doesNotContain("r1")
        server.verify()
    }

    @Test
    fun `a refused refresh is said as Atlassian says it`() {
        server
            .expect(requestTo("https://auth.atlassian.com/oauth/token"))
            .andRespond(
                withStatus(HttpStatus.FORBIDDEN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"error":"invalid_grant","error_description":"Unknown or invalid refresh token."}"""),
            )

        assertThatThrownBy { oauth.refresh("r0") }
            .isInstanceOfSatisfying(AtlassianRefused::class.java) { assertThat(it.error).isEqualTo("invalid_grant") }
            .hasMessageContaining("Unknown or invalid refresh token.")
    }

    @Test
    fun `a busy or failing Atlassian is no refusal, and is thrown to be retried`() {
        server.expect(requestTo("https://auth.atlassian.com/oauth/token")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))
        assertThatThrownBy { oauth.refresh("r0") }.isInstanceOf(RestClientResponseException::class.java)

        server.reset()
        server.expect(requestTo("https://auth.atlassian.com/oauth/token")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS))
        assertThatThrownBy { oauth.refresh("r0") }.isInstanceOf(RestClientResponseException::class.java)
    }

    @Test
    fun `the sites and the account are read with the access token`() {
        server
            .expect(requestTo("https://api.atlassian.com/oauth/token/accessible-resources"))
            .andExpect(header("Authorization", "Bearer a1"))
            .andRespond(
                withSuccess(
                    """[{"id":"cloud-1","url":"https://acme.atlassian.net/","name":"acme","scopes":["read:jira-work"]}]""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        server
            .expect(requestTo("https://api.atlassian.com/me"))
            .andExpect(header("Authorization", "Bearer a1"))
            .andRespond(withSuccess("""{"account_id":"acc-1","name":"Cruise bot","email":"bot@acme.example"}""", MediaType.APPLICATION_JSON))

        assertThat(oauth.sites("a1")).containsExactly(AtlassianSite("cloud-1", "https://acme.atlassian.net", "acme", listOf("read:jira-work")))
        assertThat(oauth.account("a1")).isEqualTo(AtlassianAccount("acc-1", "Cruise bot", "bot@acme.example"))
        server.verify()
    }
}
