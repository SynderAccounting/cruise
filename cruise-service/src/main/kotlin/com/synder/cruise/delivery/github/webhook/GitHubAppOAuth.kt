package com.synder.cruise.delivery.github.webhook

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
 * The OAuth side of Connect the GitHub App: the authorization address, the code's exchange for a user token, and the app's
 * installations that token reaches. It uses the sign-in's GitHub App (`cruise.sign-in.github`) — its client, its addresses
 * and its callback, `{app.frontend-url}/login/oauth2/code/github`, where a connection's return is told from a sign-in by its
 * `state` ([com.synder.cruise.security.GitHubAppCallbackFilter]). The token is used for the one list and forgotten.
 */
@Component
class GitHubAppOAuth(
    signIn: SignInProviderProperties,
    private val properties: GitHubAppProperties,
    private val mapper: ObjectMapper,
    http: IntegrationHttp,
    @Value("\${app.frontend-url:}") frontendUrl: String,
) {
    private val client = signIn.github
    private val restClient: RestClient = http.restClient().build()

    /** Where GitHub sends the browser back: the sign-in's callback. */
    val redirectUri: String = "${frontendUrl.trim().trimEnd('/')}/login/oauth2/code/github"

    /** Whether Connect the GitHub App can be offered: the sign-in's GitHub App and the installations' address are set. */
    val available: Boolean
        get() = client.configured && client.clientSecret.isNotBlank() && properties.installationsUri.isNotBlank()

    /** The address that asks the person to authorize the app and comes back with a code and [state]. */
    fun authorizeUrl(state: String): String =
        UriComponentsBuilder
            .fromUriString(client.authorizationUri)
            .apply { client.authorizationParameters.forEach { (name, value) -> queryParam(name, value) } }
            .queryParam("client_id", client.clientId)
            .queryParam("redirect_uri", redirectUri)
            .queryParam("state", state)
            .encode()
            .build()
            .toUriString()

    /** The user token [code] is exchanged for. */
    fun exchange(code: String): String {
        val form = LinkedMultiValueMap<String, String>()
        form.add("client_id", client.clientId)
        form.add("client_secret", client.clientSecret)
        form.add("code", code)
        form.add("redirect_uri", redirectUri)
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
            }
        // GitHub answers a refused code with 200 and an error in the body.
        answer["error"]?.asText()?.takeIf { it.isNotBlank() }?.let { error ->
            throw GitHubRefused("GitHub refused the code: $error${answer["error_description"]?.asText()?.let { " - $it" }.orEmpty()}")
        }
        return answer["access_token"]?.asText()?.takeIf { it.isNotBlank() } ?: throw GitHubRefused("GitHub sent no token for the code")
    }

    /** The app's installations [accessToken] reaches, page by page — at most [MAX_PAGES] of them. */
    fun installations(accessToken: String): List<GitHubAppInstallationRef> {
        val found = mutableListOf<GitHubAppInstallationRef>()
        for (page in 1..MAX_PAGES) {
            val uri =
                UriComponentsBuilder
                    .fromUriString(properties.installationsUri)
                    .queryParam("per_page", PAGE_SIZE)
                    .queryParam("page", page)
                    .build()
                    .toUriString()
            val answer =
                call {
                    restClient
                        .get()
                        .uri(uri)
                        .headers { it.setBearerAuth(accessToken) }
                        .accept(MediaType.parseMediaType(GITHUB_JSON))
                        .retrieve()
                        .body(String::class.java)
                }
            val listed = answer["installations"]?.filter { it.isObject }.orEmpty()
            listed.mapNotNullTo(found) { installation ->
                val id = installation["id"]?.takeIf { it.isIntegralNumber }?.asLong() ?: return@mapNotNullTo null
                val account = installation["account"]
                val login = account?.get("login")?.asText()?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
                GitHubAppInstallationRef(id, login, account["type"]?.asText()?.takeIf { it.isNotBlank() })
            }
            if (listed.size < PAGE_SIZE) break
        }
        return found
    }

    /** [request]'s answer read; a 4xx said as GitHub's refusal ([GitHubRefused]), anything else thrown as it came. */
    private fun call(request: () -> String?): JsonNode =
        try {
            mapper.readTree(request() ?: "{}")
        } catch (e: RestClientResponseException) {
            if (!e.statusCode.is4xxClientError) throw e
            val message = runCatching { mapper.readTree(e.responseBodyAsString)["message"]?.asText() }.getOrNull()
            throw GitHubRefused("GitHub refused (${e.statusCode.value()})${message?.let { ": $it" }.orEmpty()}")
        }

    private companion object {
        const val GITHUB_JSON = "application/vnd.github+json"
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 10
    }
}
