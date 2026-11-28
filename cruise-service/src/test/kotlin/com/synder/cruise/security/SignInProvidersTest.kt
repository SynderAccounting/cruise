package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientPropertiesMapper
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.core.ClientAuthenticationMethod

/** Google, GitHub and Atlassian are each offered only while their client is set up: a portal starts with none of them. */
class SignInProvidersTest {
    /** Google's client as the server sets it — or does not, for an empty [id]. */
    private fun google(
        id: String = "google-id",
        secret: String = "google-secret",
    ) = SignInProviderProperties.GoogleClient(clientId = id, clientSecret = secret)

    private fun client(
        id: String,
        parameters: Map<String, String> = emptyMap(),
    ) = SignInProviderProperties.ProviderClient(
        clientId = id,
        clientSecret = if (id.isEmpty()) "" else "$id-secret",
        authorizationUri = "https://service.example/authorize",
        tokenUri = "https://service.example/token",
        userInfoUri = "https://service.example/me",
        userNameAttribute = "id",
        scopes = listOf("read:me"),
        authorizationParameters = parameters,
    )

    @Test
    fun `a service with no client id is not offered and has no registration`() {
        val providers = SignInProviders(SignInProviderProperties(google = google()))

        assertThat(providers.available()).containsExactly(SignInProvider.GOOGLE)
        assertThat(providers.registrations.findByRegistrationId("github")).isNull()
        assertThat(providers.registrations.findByRegistrationId("google")).isNotNull()
    }

    @Test
    fun `services set up are offered after Google, Atlassian's client sent in the request's body`() {
        val providers =
            SignInProviders(
                SignInProviderProperties(
                    google = google(),
                    github = client("gh"),
                    atlassian =
                        client(
                            "at",
                            mapOf(
                                "audience" to "api.atlassian.com",
                                "prompt" to "consent",
                            ),
                        ),
                ),
            )

        assertThat(providers.available()).containsExactly(SignInProvider.GOOGLE, SignInProvider.GITHUB, SignInProvider.ATLASSIAN)
        val atlassian = providers.registrations.findByRegistrationId("atlassian")!!
        assertThat(atlassian.clientAuthenticationMethod).isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_POST)
        assertThat(atlassian.scopes).containsExactly("read:me")
        assertThat(providers.registrations.findByRegistrationId("github")!!.clientAuthenticationMethod)
            .isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
        assertThat(providers.authorizationParameters(SignInProvider.ATLASSIAN)).containsEntry("audience", "api.atlassian.com")
        assertThat(
            (providers.registrations as Iterable<ClientRegistration>).map {
                it.registrationId
            },
        ).containsExactly("google", "gh".let { "github" }, "atlassian")
    }

    @Test
    fun `a client id without its secret stops the portal from starting`() {
        assertThatThrownBy { SignInProviders(SignInProviderProperties(google = google(), github = client("gh").copy(clientSecret = ""))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("cruise.sign-in.github")
        assertThatThrownBy { SignInProviders(SignInProviderProperties(google = google(secret = ""))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("cruise.sign-in.google")
    }

    /** What Spring Boot made of the same client id and secret: Google's own addresses, the three scopes, the id token's subject. */
    @Test
    fun `Google's registration is the one Spring Boot makes of its client id and secret`() {
        val google = SignInProviders(SignInProviderProperties(google = google())).registrations.findByRegistrationId("google")!!

        assertThat(google).usingRecursiveComparison().isEqualTo(springBootGoogle())
        assertThat(google.clientId).isEqualTo("google-id")
        assertThat(google.clientSecret).isEqualTo("google-secret")
        assertThat(google.clientAuthenticationMethod).isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
        assertThat(google.scopes).containsExactlyInAnyOrder("openid", "profile", "email")
        assertThat(google.redirectUri).isEqualTo("{baseUrl}/{action}/oauth2/code/{registrationId}")
        assertThat(google.providerDetails.authorizationUri).isEqualTo("https://accounts.google.com/o/oauth2/v2/auth")
        assertThat(google.providerDetails.tokenUri).isEqualTo("https://www.googleapis.com/oauth2/v4/token")
        assertThat(google.providerDetails.jwkSetUri).isEqualTo("https://www.googleapis.com/oauth2/v3/certs")
        assertThat(google.providerDetails.userInfoEndpoint.userNameAttributeName).isEqualTo("sub")
    }

    /** A server with no Google client: the portal starts, and Google is neither offered nor reachable. */
    @Test
    fun `with no Google client there is no Google, and with no client at all nobody signs in through a service`() {
        for (unset in listOf(SignInProviderProperties.GoogleClient(), google(id = "", secret = ""), google(id = " ", secret = "left-over"))) {
            val none = SignInProviders(SignInProviderProperties(google = unset))
            assertThat(none.available()).isEmpty()
            assertThat(none.registrations.findByRegistrationId("google")).isNull()
            assertThat(none.registrations as Iterable<ClientRegistration>).isEmpty()
        }

        val gitHubAlone = SignInProviders(SignInProviderProperties(google = google(id = ""), github = client("gh")))
        assertThat(gitHubAlone.available()).containsExactly(SignInProvider.GITHUB)
    }

    /** Google's registration as Spring Boot's own mapping makes it of `spring.security.oauth2.client.registration.google`. */
    private fun springBootGoogle(): ClientRegistration {
        val properties = OAuth2ClientProperties()
        properties.registration["google"] =
            OAuth2ClientProperties.Registration().apply {
                clientId = "google-id"
                clientSecret = "google-secret"
                scope = setOf("openid", "profile", "email")
            }
        return OAuth2ClientPropertiesMapper(properties).asClientRegistrations().getValue("google")
    }
}
