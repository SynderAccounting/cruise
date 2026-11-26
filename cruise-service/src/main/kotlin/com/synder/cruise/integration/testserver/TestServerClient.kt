package com.synder.cruise.integration.testserver

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.ConnectionTrouble
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressRefused
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

private val logger = KotlinLogging.logger {}

/**
 * Client for the application that manages an organization's test servers — the one Start QA asks to deploy a task
 * (Organization settings → Test Server). It signs in the way this portal's own API does: POST /api/auth/login
 * {email,password} -> Bearer accessToken. The token is cached and refreshed once on 401 (unauthenticated API calls
 * 302-redirect to the application's interactive sign-in, so every call must carry a valid Bearer).
 *
 * Where it asks is the organization's to say, not the code's: the path of the status call
 * ([IntegrationKeys.TEST_SERVER_STATUS_PATH]), the path of the start call ([IntegrationKeys.TEST_SERVER_START_PATH]) and
 * the name under which the start call carries a server's number ([IntegrationKeys.TEST_SERVER_NUMBER_FIELD]). What the
 * application answers the status call with is this portal's contract: [TestServerReport].
 */
@Component
class TestServerClient(
    private val credentialResolver: CredentialResolver,
    private val objectMapper: ObjectMapper,
    http: IntegrationHttp,
) {
    // Time-limited, and NEVER following redirects (IntegrationHttp): a client that follows a 302 turns an
    // auth-rejected POST into a GET of the sign-in page that "succeeds" with 200 — redirects must surface
    // as 3xx so auth problems are detected, not swallowed.
    private val restClient: RestClient = http.restClient().build()

    /** Bearer tokens by application and account: two organizations' applications (or accounts) never share one. */
    private val tokens = ConcurrentHashMap<String, String>()

    private fun tokenKey(): String = "${baseUrl()}|${credentialResolver.resolve(IntegrationKeys.TEST_SERVER_EMAIL)}"

    /** Every value the connection needs is set: with one missing there is no call the portal could make. */
    fun isConfigured(): Boolean = REQUIRED.all { credentialResolver.resolveOrNull(it) != null }

    fun baseUrl(): String = credentialResolver.resolve(IntegrationKeys.TEST_SERVER_BASE_URL).trimEnd('/')

    private fun address(pathKey: String): String = baseUrl() + "/" + credentialResolver.resolve(pathKey).trim().trimStart('/')

    fun status(): TestServerReport =
        withAuth { token ->
            val entity =
                restClient
                    .get()
                    .uri(address(IntegrationKeys.TEST_SERVER_STATUS_PATH))
                    .header("Authorization", "Bearer $token")
                    .retrieve()
                    .toEntity(String::class.java)
            if (entity.statusCode.is3xxRedirection) throw AuthRedirectException(entity.statusCode.value())
            val body =
                entity.body?.takeIf { it.isNotBlank() }
                    ?: throw Failure(
                        "$APPLICATION answered the status call with nothing (HTTP ${entity.statusCode.value()}): check the status path in $WHERE.",
                        "status returned HTTP ${entity.statusCode.value()} with an empty body",
                    )
            objectMapper.readValue(body, TestServerReport::class.java)
        }

    /** Returns the application's raw response body (its own status/message) — callers surface it. */
    fun startTesting(
        jiraKey: String,
        testServerNumber: Int?,
    ): String? {
        val body =
            withAuth { token ->
                val payload =
                    buildMap<String, Any> {
                        put("jiraKey", jiraKey)
                        testServerNumber?.let { put(credentialResolver.resolve(IntegrationKeys.TEST_SERVER_NUMBER_FIELD).trim(), it) }
                    }
                val entity =
                    restClient
                        .post()
                        .uri(address(IntegrationKeys.TEST_SERVER_START_PATH))
                        .header("Authorization", "Bearer $token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toEntity(String::class.java)
                if (entity.statusCode.is3xxRedirection) throw AuthRedirectException(entity.statusCode.value())
                entity.body?.takeIf { it.isNotBlank() }
            }
        logger.info { "test server: start accepted for $jiraKey (server ${testServerNumber ?: "auto"}) — response: ${body?.take(500)}" }
        return body
    }

    /**
     * The connection check, as the open project uses it: the status call, signed in. Returns when the application answers
     * it; throws [ConnectionCheckFailed] with why not — a value that is not set, a sign-in the application refuses, an
     * application that does not answer, an answer Cruise cannot read — in a sentence that says what to do and names no
     * address. An address Cruise does not reach is said as it is ([OutboundAddressRefused]).
     */
    fun check() {
        if (!isConfigured()) throw ConnectionCheckFailed(NOT_SET_UP)
        try {
            status()
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: Failure) {
            throw ConnectionCheckFailed(e.said, e)
        } catch (e: RestClientException) {
            throw ConnectionCheckFailed(ConnectionTrouble.of(APPLICATION, CARD, e, ownAddress = true), e)
        } catch (e: Exception) {
            throw ConnectionCheckFailed(
                "$APPLICATION answered the status call with something Cruise cannot read: check the status path in $WHERE.",
                e,
            )
        }
    }

    /** Runs [block] with a Bearer token; on 401 re-logins once and retries. */
    private fun <T> withAuth(block: (String) -> T): T {
        val token = tokens[tokenKey()] ?: login()
        return try {
            block(token)
        } catch (e: RestClientResponseException) {
            if (e.statusCode.value() == 401) {
                block(login())
            } else {
                throw Failure(
                    "$APPLICATION answered ${e.statusCode.value()}: check the paths in $WHERE, and that the application is up.",
                    "request failed (${e.statusCode}): ${e.responseBodyAsString.take(300)}",
                )
            }
        } catch (e: AuthRedirectException) {
            // The app bounced us to its interactive sign-in instead of returning data —
            // the Bearer token was not accepted. A stale token is retried once with a fresh login;
            // if a fresh token still redirects, the app itself doesn't honor Bearer auth on this API.
            try {
                block(login())
            } catch (again: AuthRedirectException) {
                throw Failure(
                    "$APPLICATION sends its API calls to its sign-in page even with a fresh token (HTTP ${again.code}): it does not " +
                        "accept Bearer tokens on its API.",
                    "API requests are redirected to the interactive login (HTTP ${again.code}) even with a fresh token — " +
                        "the application does not accept Bearer tokens on its API; check how it authenticates API calls",
                )
            }
        }
    }

    private class AuthRedirectException(
        val code: Int,
    ) : RuntimeException("redirected ($code)")

    /**
     * A failure the application's answer explains: [said] is the sentence for whoever looks at the connection — no address,
     * nothing of the answer's body ([check]) — and [detail] what the jobs and Start QA have always been told.
     */
    private class Failure(
        val said: String,
        detail: String,
    ) : IntegrationException(NAME, detail)

    private fun login(): String {
        val email = credentialResolver.resolve(IntegrationKeys.TEST_SERVER_EMAIL)
        val password = credentialResolver.resolve(IntegrationKeys.TEST_SERVER_PASSWORD)
        val node =
            try {
                restClient
                    .post()
                    .uri("${baseUrl()}/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(mapOf("email" to email, "password" to password))
                    .retrieve()
                    .body(String::class.java)
                    ?.let(objectMapper::readTree)
            } catch (e: RestClientResponseException) {
                // Refused credentials are one thing to fix; any other answer says the address is not the application's.
                val status = e.statusCode.value()
                val said =
                    if (status == UNAUTHORIZED || status == FORBIDDEN) {
                        "$APPLICATION refused the sign-in ($status): check the email and password in $WHERE."
                    } else {
                        "$APPLICATION answered $status to the sign-in: check that the app URL in $WHERE is the application's root."
                    }
                throw Failure(said, "login failed (${e.statusCode}) — check the Test Server credentials in Settings")
            } ?: throw Failure(
                "$APPLICATION answered the sign-in with nothing: check that the app URL in $WHERE is the application's root.",
                "login returned an empty body (redirect or blank response) — check the app URL points at the application's root",
            )
        val token =
            node["accessToken"]?.asText()?.takeIf { it.isNotBlank() }
                ?: throw Failure(
                    "$APPLICATION answered the sign-in without a token: it does not sign in the way Cruise expects.",
                    "login response has no accessToken",
                )
        tokens[tokenKey()] = token
        return token
    }

    companion object {
        /** What an [IntegrationException] of this client is named after. */
        private const val NAME = "Test server"

        /** The application, as a sentence of the connection check names it — and the card of its values. */
        private const val APPLICATION = "The test server's application"
        private const val CARD = "Test Server"
        private val WHERE = ConnectionTrouble.where(CARD)
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403

        /** What the card, the connection test and Start QA say while a value of the connection is missing. */
        const val NOT_SET_UP =
            "The Test Server connection is not set up — set its app URL, email, password, both paths and the number field in Settings"

        private val REQUIRED =
            listOf(
                IntegrationKeys.TEST_SERVER_BASE_URL,
                IntegrationKeys.TEST_SERVER_EMAIL,
                IntegrationKeys.TEST_SERVER_PASSWORD,
                IntegrationKeys.TEST_SERVER_STATUS_PATH,
                IntegrationKeys.TEST_SERVER_START_PATH,
                IntegrationKeys.TEST_SERVER_NUMBER_FIELD,
            )
    }
}
