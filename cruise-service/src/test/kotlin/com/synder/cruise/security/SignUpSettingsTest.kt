package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The Server tab's sign-up settings: a mode that fails shut, and the two pages linked under "Create account". */
class SignUpSettingsTest {
    private val resolver: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val settings = SignUpSettings(resolver)

    private fun stored(
        key: String,
        value: String,
    ) {
        `when`(resolver.getString(key, "")).thenReturn(value)
    }

    @Test
    fun `the mode is read in any case, and anything else - unset, empty or garbage - is CLOSED`() {
        stored(PlatformSettingKeys.SIGNUP_MODE, " invite_only ")
        assertThat(settings.mode()).isEqualTo(SignupMode.INVITE_ONLY)
        stored(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        assertThat(settings.mode()).isEqualTo(SignupMode.OPEN)

        for (value in listOf("", "  ", "OPEN_SOON", "true")) {
            stored(PlatformSettingKeys.SIGNUP_MODE, value)
            assertThat(settings.mode()).describedAs(value).isEqualTo(SignupMode.CLOSED)
        }
    }

    @Test
    fun `a mode is saved as its name, and nothing else is`() {
        assertThat(settings.validate(PlatformSettingKeys.SIGNUP_MODE, " invite_only")).isEqualTo("INVITE_ONLY")
        assertThatThrownBy { settings.validate(PlatformSettingKeys.SIGNUP_MODE, "OPENED") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("platform.signup-mode is CLOSED, INVITE_ONLY or OPEN")
        assertThatThrownBy { settings.validate(PlatformSettingKeys.SIGNUP_MODE, "") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(settings.validate("delivery.other", "anything")).isEqualTo("anything")
    }

    @Test
    fun `a page linked under Create account is an https address, or empty for none`() {
        assertThat(settings.validate(PlatformSettingKeys.TERMS_URL, " https://example.com/terms ")).isEqualTo("https://example.com/terms")
        assertThat(settings.validate(PlatformSettingKeys.PRIVACY_URL, "")).isEmpty()
        for (address in listOf("http://example.com/terms", "example.com/terms", "https://", "javascript:alert(1)")) {
            assertThatThrownBy { settings.validate(PlatformSettingKeys.TERMS_URL, address) }
                .describedAs(address)
                .hasMessage("platform.terms-url is an https:// address of a page, or empty to show no link")
        }
    }

    /** One written straight to the database is not linked either: the page shows no link rather than a broken one. */
    @Test
    fun `the pages are linked while set, and not while empty or no address`() {
        stored(PlatformSettingKeys.TERMS_URL, "https://example.com/terms")
        stored(PlatformSettingKeys.PRIVACY_URL, "")
        assertThat(settings.termsUrl()).isEqualTo("https://example.com/terms")
        assertThat(settings.privacyUrl()).isNull()

        stored(PlatformSettingKeys.TERMS_URL, "ftp://example.com/terms")
        assertThat(settings.termsUrl()).isNull()
    }
}
