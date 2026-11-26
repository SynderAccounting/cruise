package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.security.SignInProviderProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.util.UriComponentsBuilder

/**
 * The OAuth 2.0 (3LO) side of Jira through Atlassian: the authorization address, the code's exchange, the refresh, the sites
 * a token reaches and its account. It uses the sign-in's Atlassian app (`cruise.sign-in.atlassian`) — its client, its
 * addresses and its callback, `{app.frontend-url}/login/oauth2/code/atlassian`, where a connection's return is told from a
 * sign-in by its `state` ([com.synder.cruise.security.JiraConnectCallbackFilter]).
 */
@Component
class JiraAtlassianOAuth(
    signIn: SignInProviderProperties,
    private val properties: JiraAtlassianProperties,
    private val mapper: ObjectMapper,
    http: IntegrationHttp,
    @Value("\${app.frontend-url:}") frontendUrl: String,
) {
    private val client = signIn.atlassian
    private val restClient: RestClient = http.restClient().build()

    /** Where Atlassian sends the browser back: the sign-in's callback. */
    val redirectUri: String = "${frontendUrl.trim().trimEnd('/')}/login/oauth2/code/atlassian"

    /** Whether Connect with Atlassian can be offered: the sign-in's Atlassian app and the Jira API's addresses are set. */
    val available: Boolean
        get() =
            client.configured &&
                client.clientSecret.isNotBlank() &&
                properties.scopes.isNotBlank() &&
                properties.resourcesUri.isNotBlank() &&
                properties.apiBaseUri.isNotBlank()

    /** The scopes the connection asks for: a site that was granted one of them is a site of the Jira API. */
    val scopes: Set<String> get() =
        properties.scopes
            .split(' ')
            .filter { it.isNotBlank() }
            .toSet()

    /** The base of [cloudId]'s Jira API, every path of the Jira client appended to it. */
    fun apiBase(cloudId: String): String = properties.apiBaseUri.trimEnd('/') + "/" + cloudId

    /** The address that asks the person for consent and comes back with a code and [state]. */
    fun authorizeUrl(state: String): String =
        UriComponentsBuilder
            .fromUriString(client.authorizationUri)
            .apply { client.authorizationParameters.forEach { (name, value) -> queryParam(name, value) } }
            .queryParam("client_id", client.clientId)
            .queryParam("scope", properties.scopes)
            .queryParam("redirect_uri", redirectUri)
            .queryParam("state", state)
            .queryParam("response_type", "code")
            .encode()
            .build()
            .toUriString()

    /** The tokens [code] is exchanged for. */
    fun exchange(code: String): AtlassianTokens =
        tokens(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to redirectUri,
        )

    /** New tokens for [refreshToken], which Atlassian spends: the answer's refresh token is the one to keep. */
    fun refresh(refreshToken: String): AtlassianTokens = tokens("grant_type" to "refresh_token", "refresh_token" to refreshToken)

    /** The sites [accessToken] reaches. */
    fun sites(accessToken: String): List<AtlassianSite> =
        call { get(properties.resourcesUri, accessToken) }
            .filter { it.isObject }
            .map { site ->
                AtlassianSite(
                    cloudId = site.text("id"),
                    url = site.text("url").trimEnd('/'),
                    name = site.text("name"),
                    scopes = site["scopes"]?.map { it.asText() }.orEmpty(),
                )
            }

    /** The account [accessToken] belongs to. */
    fun account(accessToken: String): AtlassianAccount {
        val me = call { get(client.userInfoUri, accessToken) }
        return AtlassianAccount(
            accountId = me.text("account_id"),
            name = me["name"]?.asText()?.takeIf { it.isNotBlank() },
            email = me["email"]?.asText()?.takeIf { it.isNotBlank() },
        )
    }

    private fun tokens(vararg grant: Pair<String, String>): AtlassianTokens {
        val form = LinkedMultiValueMap<String, String>()
        grant.forEach { (name, value) -> form.add(name, value) }
        // Atlassian's token endpoint reads the client's id and secret from the request's body, as the sign-in sends them.
        form.add("client_id", client.clientId)
        form.add("client_secret", client.clientSecret)
        val answer =
            call {
                restClient
                    .post()
                    .uri(client.tokenUri)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(String::class.java)
                    .let { mapper.readTree(it ?: "{}") }
            }
        return AtlassianTokens(
            accessToken = answer.text("access_token"),
            refreshToken = answer["refresh_token"]?.asText()?.takeIf { it.isNotBlank() },
            expiresInSeconds = answer["expires_in"]?.asLong()?.takeIf { it > 0 } ?: DEFAULT_EXPIRY_SECONDS,
        )
    }

    private fun get(
        uri: String,
        accessToken: String,
    ): JsonNode =
        restClient
            .get()
            .uri(uri)
            .headers { it.setBearerAuth(accessToken) }
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(String::class.java)
            .let { mapper.readTree(it ?: "{}") }

    /**
     * [request]'s answer; a refusal said as Atlassian says it ([AtlassianRefused]). Only a 4xx is a refusal: a busy or failing
     * Atlassian (408, 429, 5xx) is thrown as it came, to be retried as any other passing failure, never read as a dead
     * connection.
     */
    private fun call(request: () -> JsonNode): JsonNode =
        try {
            request()
        } catch (e: RestClientResponseException) {
            if (!e.statusCode.is4xxClientError || e.statusCode.value() in TRANSIENT) throw e
            val body = runCatching { mapper.readTree(e.responseBodyAsString) }.getOrNull()
            throw AtlassianRefused(
                error = body?.get("error")?.asText()?.takeIf { it.isNotBlank() } ?: e.statusText,
                description = body?.get("error_description")?.asText() ?: body?.get("message")?.asText(),
                status = e.statusCode.value(),
            )
        }

    private fun JsonNode.text(field: String): String =
        get(field)?.asText()?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Atlassian's answer has no $field")

    private companion object {
        /** An access token lives an hour, Atlassian says; what is assumed when an answer does not say. */
        const val DEFAULT_EXPIRY_SECONDS = 3600L

        /** The 4xx statuses that ask for a retry: a timeout, and too many requests. */
        val TRANSIENT = setOf(408, 429)
    }
}
