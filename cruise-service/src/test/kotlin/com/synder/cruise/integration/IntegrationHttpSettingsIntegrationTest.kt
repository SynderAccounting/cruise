package com.synder.cruise.integration

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.tenancy.AsSeedProject
import java.time.Duration
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.client.ResourceAccessException

/**
 * The portal's [IntegrationHttp] reads its limits from the settings, and its clients are built on it. Its settings are
 * optional — a hand-built one in a test has none and falls back to 10 s and 120 s — so this is what shows the beans got
 * them.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class IntegrationHttpSettingsIntegrationTest {
    @Autowired lateinit var integrationHttp: IntegrationHttp

    @Autowired lateinit var figmaClient: FigmaClient

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private fun set(
        key: String,
        value: String,
    ) {
        jdbc.update("INSERT INTO settings (key, value, category, encrypted) VALUES (?, ?, 'DELIVERY_SETTING', false)", key, value)
        settings.evict()
    }

    @AfterEach
    fun cleanUp() {
        jdbc.update(
            "DELETE FROM settings WHERE key IN (?, ?)",
            DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS,
            DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS,
        )
        settings.evict()
    }

    @Test
    fun `the time limits of every integration request are the ones set in the settings`() {
        set(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, "4")
        set(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, "30")

        assertThat(integrationHttp.timeouts()).isEqualTo(HttpTimeouts(Duration.ofSeconds(4), Duration.ofSeconds(30)))
    }

    @Test
    fun `a client gives up on a server that never answers once the limit set in the settings passes`() {
        set(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, "1")
        SilentServer().use { server ->
            val started = System.nanoTime()

            assertThatThrownBy { figmaClient.download("${server.url}/render.png") }.isInstanceOf(ResourceAccessException::class.java)

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
        }
    }
}
