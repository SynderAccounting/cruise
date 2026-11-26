package com.synder.cruise.security

import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * Google's client is the server's configuration (`GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`), and the portal registers it
 * itself. With it set, a sign-in starts at Google exactly as it did when Spring Boot made the registration: Google's
 * address, this server's client, the three scopes, a state, a nonce and a code challenge, the account chooser, and the
 * portal's own address to come back to.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class GoogleClientIntegrationTest {
    @Autowired lateinit var environment: Environment

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test
    fun `a Google sign-in starts at Google with this server's client, its scopes and the request's proofs`() {
        val port = environment.getRequiredProperty("local.server.port")
        val response =
            http.send(
                HttpRequest.newBuilder(URI("http://localhost:$port/oauth2/authorization/google")).build(),
                HttpResponse.BodyHandlers.discarding(),
            )

        assertThat(response.statusCode()).isEqualTo(302)
        val location = URI(response.headers().firstValue("Location").orElseThrow())
        assertThat("${location.scheme}://${location.host}${location.path}").isEqualTo("https://accounts.google.com/o/oauth2/v2/auth")
        val query =
            location.rawQuery.split("&").associate {
                URLDecoder.decode(it.substringBefore("="), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8)
            }
        assertThat(query["response_type"]).isEqualTo("code")
        assertThat(query["client_id"]).isEqualTo("test-client-id")
        assertThat(query["scope"]).isEqualTo("openid profile email")
        assertThat(query["redirect_uri"]).isEqualTo("http://localhost:$port/login/oauth2/code/google")
        assertThat(query["state"]).isNotBlank()
        assertThat(query["nonce"]).isNotBlank()
        assertThat(query["code_challenge"]).isNotBlank()
        assertThat(query["code_challenge_method"]).isEqualTo("S256")
        assertThat(query["prompt"]).isEqualTo("select_account")
        assertThat(query.keys).hasSize(9)
    }
}
