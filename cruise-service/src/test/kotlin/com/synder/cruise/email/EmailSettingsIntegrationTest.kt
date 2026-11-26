package com.synder.cruise.email

import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * The Email section as the platform admin sets it on the Server tab: the SMTP user name and password — rows
 * seeded empty — are stored encrypted and read back decrypted for a message; a value the section does not take is
 * refused; sending starts once it is switched on with a host.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class EmailSettingsIntegrationTest {
    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var repository: SettingsRepository

    @Autowired lateinit var email: EmailSettings

    @BeforeEach
    fun asThePlatformAdmin() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("root@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
    }

    @AfterEach
    fun tearDown() {
        set(PlatformSettingKeys.EMAIL_SMTP_HOST, "")
        set(PlatformSettingKeys.EMAIL_ENABLED, "false")
        // The two secrets go back to their seeded rows: empty, encrypted, their descriptions kept.
        listOf(PlatformSettingKeys.EMAIL_SMTP_USERNAME, PlatformSettingKeys.EMAIL_SMTP_PASSWORD).forEach { key ->
            repository.findAllByKey(key).filter { it.orgId == null && it.projectId == null }.forEach { row ->
                row.value = ""
                repository.save(row)
            }
        }
        SecurityContextHolder.clearContext()
    }

    private fun set(
        key: String,
        value: String,
    ) = settingsService.putPlatform(key, SettingEntryRequest(value = value))

    @Test
    fun `the credentials are stored encrypted and read back for a message, and sending starts with the switch and a host`() {
        set(PlatformSettingKeys.EMAIL_SMTP_USERNAME, "smtp-user@acme.example")
        set(PlatformSettingKeys.EMAIL_SMTP_PASSWORD, "smtp-api-key-of-the-portal")
        set(PlatformSettingKeys.EMAIL_SMTP_HOST, "Smtp.Example.com")
        assertThat(email.deliveryOn()).describedAs("still switched off").isFalse()

        set(PlatformSettingKeys.EMAIL_ENABLED, "true")

        val stored = repository.findAllByKey(PlatformSettingKeys.EMAIL_SMTP_PASSWORD).single()
        assertThat(stored.encrypted).isTrue()
        assertThat(stored.value).doesNotContain("smtp-api-key")
        val config = email.current()
        assertThat(config.username).isEqualTo("smtp-user@acme.example")
        assertThat(config.password).isEqualTo("smtp-api-key-of-the-portal")
        assertThat(config.host).isEqualTo("smtp.example.com")
        assertThat(config.delivering).isTrue()
        assertThat(email.deliveryOn()).isTrue()
    }

    @Test
    fun `a host with a scheme, or a second sender, is refused when saved`() {
        val refused = IllegalArgumentException::class.java
        assertThatThrownBy { set(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtps://smtp.example.com") }.isInstanceOf(refused)
        val sender = email.current().fromAddress
        assertThatThrownBy { set(PlatformSettingKeys.EMAIL_FROM_ADDRESS, "Cruise <cruise@example.com>") }.isInstanceOf(refused)

        assertThat(email.current().fromAddress).isEqualTo(sender).contains("@")
    }
}
