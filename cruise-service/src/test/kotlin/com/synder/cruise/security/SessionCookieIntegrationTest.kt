package com.synder.cruise.security

import java.net.URI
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
 * The session cookie Google sign-in leaves in the browser authenticates API calls by itself, and the API takes no CSRF
 * token. `SameSite=Lax` keeps that cookie off a request another site sends — a form posted from a page somewhere else —
 * while the browser still sends it on the top-level GET by which Google returns from sign-in. Without the attribute,
 * Safari and Firefox send it on that post, and Chrome does for two minutes after the cookie is set.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class SessionCookieIntegrationTest {
    @Autowired lateinit var environment: Environment

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test
    fun `the session cookie that starts a Google sign-in is SameSite=Lax`() {
        val port = environment.getRequiredProperty("local.server.port")
        val response =
            http.send(
                HttpRequest.newBuilder(URI("http://localhost:$port/oauth2/authorization/google")).build(),
                HttpResponse.BodyHandlers.discarding(),
            )

        assertThat(response.statusCode()).isEqualTo(302)
        val session = response.headers().allValues("Set-Cookie").single { it.startsWith("JSESSIONID=") }
        assertThat(session.split(";").map { it.trim() }).contains("SameSite=Lax", "HttpOnly")
    }
}
