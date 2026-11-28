package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.stereotype.Component

/**
 * Every service the portal signs in with now, each only while its client id is set: Google, GitHub and Atlassian, from
 * `cruise.sign-in` (`GOOGLE_CLIENT_ID`, `GITHUB_SIGN_IN_CLIENT_ID`, `ATLASSIAN_SIGN_IN_CLIENT_ID` and their secrets). The
 * security chain's sign-in uses [registrations], so a service that is not set up has no `/oauth2/authorization/…` at all,
 * and a portal with none of them signs people in by password alone.
 *
 * Google's client is not kept under Spring Boot's `spring.security.oauth2.client.registration`: Spring Boot checks every
 * registration there when it starts and refuses one whose client id is empty, so a portal without Google would not start.
 * [SignInClients] gives [registrations] to the application as its one ClientRegistrationRepository.
 */
@Component
class SignInProviders(
    private val properties: SignInProviderProperties,
) {
    private val all: Map<String, ClientRegistration> =
        listOfNotNull(
            google(properties.google),
            registration(SignInProvider.GITHUB, properties.github, ClientAuthenticationMethod.CLIENT_SECRET_BASIC),
            // Atlassian's token endpoint reads the client's id and secret from the request's body.
            registration(SignInProvider.ATLASSIAN, properties.atlassian, ClientAuthenticationMethod.CLIENT_SECRET_POST),
        ).associateBy { it.registrationId }

    /** The registrations of the services set up, for the security chain's sign-in: none when no service is. */
    val registrations: ClientRegistrationRepository = Registrations()

    /** The services set up now, in the order their buttons show: Google first. */
    fun available(): List<SignInProvider> = SignInProvider.entries.filter { isAvailable(it) }

    fun isAvailable(provider: SignInProvider): Boolean = registrations.findByRegistrationId(provider.registrationId) != null

    /** The query parameters [provider]'s authorization request carries besides the standard ones. */
    fun authorizationParameters(provider: SignInProvider): Map<String, String> =
        when (provider) {
            SignInProvider.GOOGLE -> emptyMap()
            SignInProvider.GITHUB -> properties.github.authorizationParameters
            SignInProvider.ATLASSIAN -> properties.atlassian.authorizationParameters
        }

    /** Where GitHub's addresses of the signed-in person are read. */
    val githubEmailsUri: String get() = properties.github.emailsUri

    /**
     * Google's registration: Spring Security's description of Google — its addresses, the three scopes, the id token's
     * subject as the person's id — with this server's client; null while the client id is unset. It is the registration
     * Spring Boot makes of the same client.
     */
    private fun google(client: SignInProviderProperties.GoogleClient): ClientRegistration? {
        if (!client.configured) return null
        check(client.clientSecret.isNotBlank()) { "cruise.sign-in.google: the client id is set but the client secret is not" }
        return CommonOAuth2Provider.GOOGLE
            .getBuilder(SignInProvider.GOOGLE.registrationId)
            .clientId(client.clientId)
            .clientSecret(client.clientSecret)
            .build()
    }

    private fun registration(
        provider: SignInProvider,
        client: SignInProviderProperties.ProviderClient,
        authentication: ClientAuthenticationMethod,
    ): ClientRegistration? {
        if (!client.configured) return null
        check(client.clientSecret.isNotBlank()) { "cruise.sign-in.${provider.registrationId}: the client id is set but the client secret is not" }
        return ClientRegistration
            .withRegistrationId(provider.registrationId)
            .clientName(provider.title)
            .clientId(client.clientId)
            .clientSecret(client.clientSecret)
            .clientAuthenticationMethod(authentication)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .scope(client.scopes)
            .authorizationUri(client.authorizationUri)
            .tokenUri(client.tokenUri)
            .userInfoUri(client.userInfoUri)
            .userNameAttributeName(client.userNameAttribute)
            .build()
    }

    private inner class Registrations :
        ClientRegistrationRepository,
        Iterable<ClientRegistration> {
        override fun findByRegistrationId(registrationId: String): ClientRegistration? = all[registrationId]

        override fun iterator(): Iterator<ClientRegistration> = all.values.iterator()
    }
}
