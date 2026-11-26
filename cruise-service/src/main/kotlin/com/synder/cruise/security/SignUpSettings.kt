package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The Server tab's Sign-up settings that decide who may come in: the mode ([mode]) and the pages linked under "Create
 * account" ([termsUrl], [privacyUrl]). Read through [DeliverySettingsResolver] — cached, forgotten on every save — so a
 * change applies at the next request. The mode fails shut: unset, empty or unreadable is CLOSED. Also the check their values
 * pass when they are saved.
 */
@Component
class SignUpSettings(
    private val settings: DeliverySettingsResolver,
) : SettingValidator {
    /** The last unreadable mode the log was told of, so a bad row is reported once, not on every request. */
    private val reported = AtomicReference<String?>()

    /** The sign-up mode in force now. */
    fun mode(): SignupMode {
        val stored = settings.getString(PlatformSettingKeys.SIGNUP_MODE, "")
        val mode = SignupMode.parse(stored)
        if (mode == null && stored.isNotBlank() && reported.getAndSet(stored) != stored) {
            logger.warn { "${PlatformSettingKeys.SIGNUP_MODE} is \"${stored.take(MAX_ECHOED)}\", no sign-up mode: sign-up stays CLOSED" }
        }
        return mode ?: SignupMode.CLOSED
    }

    /** The Terms page to link under "Create account"; null while none is set. */
    fun termsUrl(): String? = link(PlatformSettingKeys.TERMS_URL)

    /** The Privacy Policy page to link under "Create account"; null while none is set. */
    fun privacyUrl(): String? = link(PlatformSettingKeys.PRIVACY_URL)

    private fun link(key: String): String? = settings.getString(key, "").trim().takeIf(::isPageAddress)

    override fun validate(
        key: String,
        value: String,
    ): String =
        when (key) {
            PlatformSettingKeys.SIGNUP_MODE ->
                SignupMode.parse(value)?.name ?: throw IllegalArgumentException("$key is CLOSED, INVITE_ONLY or OPEN")
            PlatformSettingKeys.TERMS_URL, PlatformSettingKeys.PRIVACY_URL -> {
                val address = value.trim()
                require(address.isEmpty() || isPageAddress(address)) { "$key is an https:// address of a page, or empty to show no link" }
                address
            }
            else -> value
        }

    companion object {
        private const val MAX_ECHOED = 100

        /** Whether [value] is an absolute https address of a page — what the sign-up page may link to. */
        fun isPageAddress(value: String): Boolean {
            val address = runCatching { URI(value) }.getOrNull() ?: return false
            return address.scheme == "https" && !address.host.isNullOrBlank()
        }
    }
}
