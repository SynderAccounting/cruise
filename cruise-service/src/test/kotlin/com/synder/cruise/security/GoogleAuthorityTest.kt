package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.oauth2.core.oidc.user.OidcUser

/**
 * Google vouches for an address only where Google's documentation says it is authoritative — a
 * Google Workspace account (`hd`), or an address of a Google consumer domain (Gmail) — and only for an address it has
 * verified. The consumer domains are a server setting, seeded as Google documents them; they fail shut.
 */
class GoogleAuthorityTest {
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val authority = GoogleAuthority(settings)

    init {
        consumerDomains("""["gmail.com", "googlemail.com"]""")
    }

    private fun consumerDomains(value: String) {
        `when`(settings.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")).thenReturn(value)
    }

    /** Google's sign-in of [email], verified or not, from the Workspace of [hostedDomain] (none: a consumer account). */
    private fun signIn(
        email: String,
        verified: Boolean? = true,
        hostedDomain: String? = null,
    ): OidcUser = googleSignInOf(email, verified, hostedDomain).principal as OidcUser

    @Test
    fun `a verified Gmail address needs no Workspace`() {
        assertThat(authority.vouches(signIn("kate@gmail.com"))).isTrue()
        assertThat(authority.vouches(signIn("kate@GoogleMail.com"))).isTrue()
    }

    @Test
    fun `a verified address of any other domain is vouched for only from a Workspace`() {
        assertThat(authority.vouches(signIn("pat@contractor.example"))).isFalse()
        assertThat(authority.vouches(signIn("kate@acme.example"))).isFalse()
        assertThat(authority.vouches(signIn("kate@acme.example", hostedDomain = "acme.example"))).isTrue()
        assertThat(authority.vouches(signIn("kate@acme.test", hostedDomain = "acme.example"))).describedAs("a Workspace's other domain").isTrue()
    }

    @Test
    fun `an address Google has not verified never is, Gmail and Workspace included`() {
        for (verified in listOf(false, null)) {
            assertThat(authority.vouches(signIn("kate@gmail.com", verified = verified))).isFalse()
            assertThat(authority.vouches(signIn("kate@acme.example", verified = verified, hostedDomain = "acme.example"))).isFalse()
        }
    }

    /** Fails shut: with no consumer domain to read, Workspace accounts alone are vouched for. */
    @Test
    fun `with the consumer domains unset, emptied or unreadable, only Workspace accounts are vouched for`() {
        for (value in listOf("", "[]", "gmail.com", """{"domains": ["gmail.com"]}""")) {
            consumerDomains(value)

            assertThat(authority.vouches(signIn("kate@gmail.com"))).describedAs(value).isFalse()
            assertThat(authority.vouches(signIn("kate@acme.example", hostedDomain = "acme.example"))).describedAs(value).isTrue()
        }
    }
}
