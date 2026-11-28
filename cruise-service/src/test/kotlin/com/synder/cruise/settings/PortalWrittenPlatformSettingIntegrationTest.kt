package com.synder.cruise.settings

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import com.synder.cruise.settings.service.SettingsService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/**
 * The one server setting the portal writes itself, at a new installation's first start: the session sandbox's switch — only
 * while its value holds what the caller expects, and no other key. The context is SettingsOverrideIntegrationTest's.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class PortalWrittenPlatformSettingIntegrationTest {
    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var settings: DeliverySettingsResolver

    private val key = DeliverySettingKeys.SESSION_SANDBOX

    @Test
    fun `the sandbox's switch is turned on only while it is off, and back`() {
        assertThat(SessionSandboxSetting.isOn(settings)).describedAs("the test database's").isFalse()
        try {
            assertThat(settingsService.putPlatformByPortal(key, "on") { it == null || it == "off" }).isTrue()
            assertThat(SessionSandboxSetting.isOn(settings)).isTrue()
            assertThat(settingsService.putPlatformByPortal(key, "on") { it == null || it == "off" }).describedAs("on already").isFalse()
        } finally {
            settingsService.putPlatformByPortal(key, "off") { true }
        }
        assertThat(SessionSandboxSetting.isOn(settings)).isFalse()
    }

    @Test
    fun `no other server setting, and no value the switch refuses`() {
        assertThatThrownBy { settingsService.putPlatformByPortal(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, "9") { true } }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(settingsService.putPlatformByPortal(key, "maybe") { false }).describedAs("its value does not hold: nothing read").isFalse()
        assertThatThrownBy { settingsService.putPlatformByPortal(key, "maybe") { true } }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(SessionSandboxSetting.isOn(settings)).isFalse()
    }
}
