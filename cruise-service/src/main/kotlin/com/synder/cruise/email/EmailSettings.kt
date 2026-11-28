package com.synder.cruise.email

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.dto.MASKED_VALUE
import org.springframework.stereotype.Component

/** A secret as text shows it: its mask when it is set, null when it is not — never the secret. */
internal fun masked(secret: String?): String? = secret?.let { MASKED_VALUE }

/**
 * The Server tab's Email section, read for every message — a change applies to the next one, no restart.
 * The values come through [DeliverySettingsResolver] (cached, forgotten on every save); the user name and the password
 * are secrets, stored encrypted and read decrypted through [CredentialResolver]. What a save may store is
 * [EmailSettingsCheck]'s to say.
 */
@Component
class EmailSettings(
    private val settings: DeliverySettingsResolver,
    private val credentials: CredentialResolver,
) {
    /**
     * The settings now, the secrets included — each without the whitespace around it, which an older saved value
     * may still carry (a pasted trailing space made the mail server refuse the sign-in, 535); saves trim it since.
     */
    fun current(): EmailConfig =
        withoutSecrets().copy(
            username = credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_USERNAME)?.trim()?.ifEmpty { null },
            password = credentials.resolveOrNull(PlatformSettingKeys.EMAIL_SMTP_PASSWORD)?.trim()?.ifEmpty { null },
        )

    /** Whether messages are sent now — asked by the sign-in page, so the secrets are not read for it. */
    fun deliveryOn(): Boolean = withoutSecrets().delivering

    private fun withoutSecrets(): EmailConfig =
        EmailConfig(
            enabled = settings.getBoolean(PlatformSettingKeys.EMAIL_ENABLED, false),
            host = text(PlatformSettingKeys.EMAIL_SMTP_HOST)?.lowercase(),
            port = text(PlatformSettingKeys.EMAIL_SMTP_PORT)?.toIntOrNull()?.takeIf { it in PORTS },
            security = SmtpSecurity.parse(text(PlatformSettingKeys.EMAIL_SMTP_TLS)),
            fromAddress = text(PlatformSettingKeys.EMAIL_FROM_ADDRESS),
            fromName = text(PlatformSettingKeys.EMAIL_FROM_NAME),
            replyTo = text(PlatformSettingKeys.EMAIL_REPLY_TO),
        )

    private fun text(key: String): String? = settings.getString(key, "").trim().ifEmpty { null }

    companion object {
        /** The ports a server listens on. */
        val PORTS = 1..65535
    }
}
