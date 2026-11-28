package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.service.ProviderUserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.core.user.DefaultOAuth2User

/** What GitHub's and Atlassian's sign-ins say about the person, as the portal reads it (ACME-1458). */
class ProviderProfileTest {
    private fun user(
        attributes: Map<String, Any>,
        key: String,
    ) = DefaultOAuth2User(listOf(SimpleGrantedAuthority("OAUTH2_USER")), attributes, key)

    @Test
    fun `GitHub's profile vouches only for the verified primary address, never the profile's own email`() {
        val verified =
            ProviderProfile.of(
                SignInProvider.GITHUB,
                user(
                    mapOf(
                        "id" to 42,
                        "login" to "ada",
                        "name" to "Ada King Lovelace",
                        "email" to "public@typed.example",
                        ProviderProfile.GITHUB_VERIFIED_EMAIL to "ada@acme.example",
                    ),
                    "id",
                ),
            )
        assertThat(verified).isEqualTo(ProviderProfile(SignInProvider.GITHUB, "42", "ada", "ada@acme.example", true, "Ada", "King Lovelace"))

        val unverified = ProviderProfile.of(SignInProvider.GITHUB, user(mapOf("id" to 42, "login" to "ada", "email" to "public@typed.example"), "id"))
        assertThat(unverified.email).isNull()
        assertThat(unverified.emailVouched).isFalse()
        assertThat(unverified.firstName).isNull()
    }

    @Test
    fun `Atlassian's profile gives its address but never vouches for it`() {
        val profile =
            ProviderProfile.of(
                SignInProvider.ATLASSIAN,
                user(mapOf("account_id" to "557058:abc", "email" to "ada@acme.example", "name" to "Ada"), "account_id"),
            )

        assertThat(
            profile,
        ).isEqualTo(ProviderProfile(SignInProvider.ATLASSIAN, "557058:abc", "ada@acme.example", "ada@acme.example", false, "Ada", null))
    }

    @Test
    fun `Google's sign-in is not read here`() {
        assertThatThrownBy { ProviderProfile.of(SignInProvider.GOOGLE, user(mapOf("sub" to "1"), "sub")) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `GitHub's list names the verified primary address, or none`() {
        val emails =
            listOf(
                mapOf("email" to "old@acme.example", "primary" to false, "verified" to true),
                mapOf("email" to " ada@acme.example ", "primary" to true, "verified" to true),
            )
        assertThat(ProviderUserService.primaryVerified(emails)).isEqualTo("ada@acme.example")
        assertThat(ProviderUserService.primaryVerified(listOf(mapOf("email" to "ada@acme.example", "primary" to true, "verified" to false)))).isNull()
        assertThat(ProviderUserService.primaryVerified(listOf(mapOf("email" to "ada@acme.example", "primary" to false, "verified" to true)))).isNull()
        assertThat(ProviderUserService.primaryVerified(emptyList())).isNull()
    }
}
