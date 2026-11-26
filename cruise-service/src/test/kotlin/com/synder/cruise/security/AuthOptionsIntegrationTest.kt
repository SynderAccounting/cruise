package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * `GET /api/auth/options` over HTTP, as the sign-in page asks before anybody signs in: the seeded sign-up mode
 * (CLOSED), pages (none) and email sending (off), and a change on the Server tab at the next request.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AuthOptionsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val http = HttpClient.newHttpClient()

    private fun options(): JsonNode {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}/api/auth/options"))
                .header("Authorization", "Bearer not-a-token")
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        assertThat(response.statusCode()).isEqualTo(200)
        return ObjectMapper().readTree(response.body())
    }

    @Test
    fun `the sign-up mode is CLOSED and no page is linked, as seeded`() {
        val options = options()

        assertThat(options.path("signupMode").asText()).isEqualTo("CLOSED")
        assertThat(options.path("signUp").asBoolean(true)).isFalse()
        assertThat(options.path("termsUrl").isNull).isTrue()
        assertThat(options.path("privacyUrl").isNull).isTrue()
        assertThat(options.path("emailDelivery").asBoolean(true)).describedAs("email sending is off, as seeded").isFalse()
    }

    @Test
    fun `a mode, a page and email sending set on the Server tab count from the next request`() {
        val seeded = platformValues()
        try {
            setPlatformValue(PlatformSettingKeys.SIGNUP_MODE, "INVITE_ONLY")
            setPlatformValue(PlatformSettingKeys.PRIVACY_URL, "https://example.com/privacy")
            setPlatformValue(PlatformSettingKeys.EMAIL_ENABLED, "true")
            setPlatformValue(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtp.example.com")

            val options = options()

            assertThat(options.path("signupMode").asText()).isEqualTo("INVITE_ONLY")
            assertThat(options.path("signUp").asBoolean(false)).isTrue()
            assertThat(options.path("privacyUrl").asText()).isEqualTo("https://example.com/privacy")
            assertThat(options.path("emailDelivery").asBoolean(false)).isTrue()
        } finally {
            seeded.forEach(::setPlatformValue)
        }
    }

    private fun platformValues(): Map<String, String> =
        listOf(
            PlatformSettingKeys.SIGNUP_MODE,
            PlatformSettingKeys.PRIVACY_URL,
            PlatformSettingKeys.EMAIL_ENABLED,
            PlatformSettingKeys.EMAIL_SMTP_HOST,
        ).associateWith { key ->
            jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL", String::class.java, key)!!
        }

    /** The platform row of [key] set as an administrator's save would leave it, the cached value forgotten. */
    private fun setPlatformValue(
        key: String,
        value: String,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }
}
