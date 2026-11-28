package com.synder.cruise.email

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** The Server tab's Email section: read as set — nothing of the code's own — and checked when saved. */
class EmailSettingsTest {
    private val resolver: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val credentials: CredentialResolver = mock(CredentialResolver::class.java)
    private val settings = EmailSettings(resolver, credentials)
    private val check = EmailSettingsCheck()

    /** The rows as the migration seeds them, with [changes] on top. */
    private fun stored(vararg changes: Pair<String, String>) {
        val rows =
            mapOf(
                PlatformSettingKeys.EMAIL_SMTP_HOST to "",
                PlatformSettingKeys.EMAIL_SMTP_PORT to "587",
                PlatformSettingKeys.EMAIL_SMTP_TLS to "STARTTLS",
                PlatformSettingKeys.EMAIL_FROM_ADDRESS to "hello@example.com",
                PlatformSettingKeys.EMAIL_FROM_NAME to "Cruise",
                PlatformSettingKeys.EMAIL_REPLY_TO to "",
            ) + changes
        rows.forEach { (key, value) -> `when`(resolver.getString(key, "")).thenReturn(value) }
        val enabled = changes.toMap()[PlatformSettingKeys.EMAIL_ENABLED] == "true"
        `when`(resolver.getBoolean(PlatformSettingKeys.EMAIL_ENABLED, false)).thenReturn(enabled)
    }

    @Test
    fun `as seeded, nothing is sent - no host - and the secrets are read only for a message`() {
        stored()

        assertThat(settings.deliveryOn()).isFalse()
        verify(credentials, never()).resolveOrNull(anyString())
        val config = settings.current()
        assertThat(config.missing()).isEqualTo("No SMTP host is set")
        assertThat(config.delivering).isFalse()
        assertThat(config.fromAddress).isEqualTo("hello@example.com")
        assertThat(config.security).isEqualTo(SmtpSecurity.STARTTLS)
    }

    @Test
    fun `switched on with a host, messages go out through the stored server and credentials`() {
        stored(PlatformSettingKeys.EMAIL_ENABLED to "true", PlatformSettingKeys.EMAIL_SMTP_HOST to "Smtp.Example.com")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_USERNAME)).thenReturn("smtp-user@acme.example")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_PASSWORD)).thenReturn("smtp-password")

        val config = settings.current()

        assertThat(settings.deliveryOn()).isTrue()
        assertThat(config.delivering).isTrue()
        assertThat(config.host).isEqualTo("smtp.example.com")
        assertThat(config.port).isEqualTo(587)
        assertThat(config.username).isEqualTo("smtp-user@acme.example")
        assertThat(config.password).isEqualTo("smtp-password")
    }

    /** A pasted trailing space made Mandrill refuse the sign-in (535): a value saved before saves trimmed it is read without it. */
    @Test
    fun `the user name and the password are read without the whitespace around them`() {
        stored(PlatformSettingKeys.EMAIL_ENABLED to "true", PlatformSettingKeys.EMAIL_SMTP_HOST to "smtp.example.com")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_USERNAME)).thenReturn(" smtp-user@acme.example ")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_PASSWORD)).thenReturn("md-api-key \n")

        val config = settings.current()

        assertThat(config.username).isEqualTo("smtp-user@acme.example")
        assertThat(config.password).isEqualTo("md-api-key")
    }

    /** The settings written out whole — by a log line, an exception's message, a debugger — show no secret. */
    @Test
    fun `the settings as text mask the user name and the password`() {
        stored(PlatformSettingKeys.EMAIL_ENABLED to "true", PlatformSettingKeys.EMAIL_SMTP_HOST to "smtp.example.com")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_USERNAME)).thenReturn("smtp-user@acme.example")
        `when`(credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_PASSWORD)).thenReturn("smtp-api-key-of-the-portal")

        val text = settings.current().toString()

        assertThat(text).contains("host=smtp.example.com").contains("password=••••••••")
        assertThat(text).doesNotContain("smtp-api-key-of-the-portal").doesNotContain("smtp-user@acme.example")
        assertThat(settings.current().copy(password = null).toString()).contains("password=null")
    }

    /** A value no save lets through — written straight to the database — is not set, never a guess. */
    @Test
    fun `a port or a security that is none is not set, and nothing is sent`() {
        stored(PlatformSettingKeys.EMAIL_ENABLED to "true", PlatformSettingKeys.EMAIL_SMTP_HOST to "smtp.example.com")
        `when`(resolver.getString(PlatformSettingKeys.EMAIL_SMTP_PORT, "")).thenReturn("70000")
        assertThat(settings.current().missing()).isEqualTo("No SMTP port is set")

        `when`(resolver.getString(PlatformSettingKeys.EMAIL_SMTP_PORT, "")).thenReturn("465")
        `when`(resolver.getString(PlatformSettingKeys.EMAIL_SMTP_TLS, "")).thenReturn("NONE")
        assertThat(settings.current().missing()).isEqualTo("The SMTP security is neither STARTTLS nor TLS")
        assertThat(settings.deliveryOn()).isFalse()
    }

    @Test
    fun `a host is a bare host name, saved in lower case, or empty`() {
        val key = PlatformSettingKeys.EMAIL_SMTP_HOST
        assertThat(check.validate(key, " SMTP-Relay.Mail.Example.com ")).isEqualTo("smtp-relay.mail.example.com")
        assertThat(check.validate(key, "")).isEmpty()
        for (host in listOf("smtp://smtp.example.com", "smtp.example.com:587", "smtp.example.com/x", "smtp example.com", "-smtp.example.com")) {
            assertThatThrownBy { check.validate(key, host) }
                .describedAs(host)
                .hasMessage("platform.email.smtp-host is a host name, such as smtp.example.com — no scheme, port or path")
        }
    }

    @Test
    fun `a port is a number from 1 to 65535, the security STARTTLS or TLS`() {
        val port = PlatformSettingKeys.EMAIL_SMTP_PORT
        assertThat(check.validate(port, " 465 ")).isEqualTo("465")
        for (value in listOf("0", "65536", "", "587a")) {
            assertThatThrownBy { check.validate(port, value) }.describedAs(value).isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(check.validate(PlatformSettingKeys.EMAIL_SMTP_TLS, "starttls")).isEqualTo("STARTTLS")
        assertThatThrownBy { check.validate(PlatformSettingKeys.EMAIL_SMTP_TLS, "NONE") }.hasMessage("platform.email.smtp-tls is STARTTLS or TLS")
    }

    @Test
    fun `the sender and the reply-to are one bare address each, the name one line`() {
        val from = PlatformSettingKeys.EMAIL_FROM_ADDRESS
        assertThat(check.validate(from, " hello@example.com ")).isEqualTo("hello@example.com")
        for (address in listOf("", "Cruise <hello@example.com>", "hello", "a@b.example, c@d.example")) {
            assertThatThrownBy { check.validate(from, address) }.describedAs(address).isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(check.validate(PlatformSettingKeys.EMAIL_REPLY_TO, "")).isEmpty()
        assertThat(check.validate(PlatformSettingKeys.EMAIL_REPLY_TO, "support@example.com")).isEqualTo("support@example.com")
        assertThat(check.validate(PlatformSettingKeys.EMAIL_FROM_NAME, " Cruise ")).isEqualTo("Cruise")
        assertThatThrownBy { check.validate(PlatformSettingKeys.EMAIL_FROM_NAME, "Cruise\r\nBcc: x@evil.example") }
            .hasMessage("platform.email.from-name is a name of one line, 100 characters at most")
        assertThat(check.validate(PlatformSettingKeys.EMAIL_SMTP_PASSWORD, " kept as typed ")).isEqualTo(" kept as typed ")
    }
}
