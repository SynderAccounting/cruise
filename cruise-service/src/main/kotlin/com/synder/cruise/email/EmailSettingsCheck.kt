package com.synder.cruise.email

import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import org.springframework.stereotype.Component

/**
 * The check the Email section's values pass when they are saved: a host name, a port, one of the two securities, one
 * address each for the sender and the reply-to, a name of one line. A bean of its own with nothing to inject: the settings
 * service is built with every check, and [EmailSettings] reads its secrets through that service ([CredentialResolver]) —
 * one bean doing both would need itself to be built.
 */
@Component
class EmailSettingsCheck : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        val trimmed = value.trim()
        when (key) {
            PlatformSettingKeys.EMAIL_SMTP_HOST -> {
                val host = trimmed.lowercase()
                require(host.isEmpty() || HOST.matches(host)) { "$key is a host name, such as smtp.example.com — no scheme, port or path" }
                return host
            }
            PlatformSettingKeys.EMAIL_SMTP_PORT ->
                require(trimmed.toIntOrNull()?.let { it in PORTS } == true) { "$key is a port number from 1 to 65535" }
            PlatformSettingKeys.EMAIL_SMTP_TLS ->
                return SmtpSecurity.parse(trimmed)?.name ?: throw IllegalArgumentException("$key is STARTTLS or TLS")
            PlatformSettingKeys.EMAIL_FROM_ADDRESS ->
                require(isAddress(trimmed)) { "$key is one email address, such as hello@example.com" }
            PlatformSettingKeys.EMAIL_REPLY_TO ->
                require(trimmed.isEmpty() || isAddress(trimmed)) { "$key is one email address, or empty for the sender's" }
            PlatformSettingKeys.EMAIL_FROM_NAME ->
                require(trimmed.length <= MAX_NAME && trimmed.none(Char::isISOControl)) { "$key is a name of one line, $MAX_NAME characters at most" }
            else -> return value
        }
        return trimmed
    }

    companion object {
        private val PORTS = EmailSettings.PORTS
        private const val MAX_NAME = 100

        /** A host name: letters, digits and inner hyphens in labels joined by dots — no scheme, no port, no path. */
        private val HOST = Regex("^(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")

        /** Whether [value] is one bare email address: no name, no angle brackets. */
        fun isAddress(value: String): Boolean =
            try {
                InternetAddress(value, true).let { it.personal == null && it.address == value && '@' in value }
            } catch (_: AddressException) {
                false
            }
    }
}
