package com.synder.cruise.security.service

import com.synder.cruise.security.ProviderProfile
import com.synder.cruise.security.SignInProviders
import com.synder.cruise.security.domain.SignInProvider
import java.net.http.HttpClient
import java.time.Duration
import mu.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.body

private val logger = KotlinLogging.logger {}

/**
 * Reads who a GitHub or Atlassian sign-in is: Spring's own user-info call, and for GitHub one more — its list of
 * the person's addresses, the only place that says which one is primary and whether GitHub verified it. That address goes
 * into the user as [ProviderProfile.GITHUB_VERIFIED_EMAIL]; none goes in when GitHub verified no primary address. Google's
 * sign-in is OpenID Connect and never comes here.
 */
@Service
class ProviderUserService(
    private val providers: SignInProviders,
) : OAuth2UserService<OAuth2UserRequest, OAuth2User> {
    private val delegate = DefaultOAuth2UserService()

    private val http: RestClient =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply { setReadTimeout(READ_TIMEOUT) },
            ).build()

    override fun loadUser(request: OAuth2UserRequest): OAuth2User {
        val user = delegate.loadUser(request)
        if (request.clientRegistration.registrationId != SignInProvider.GITHUB.registrationId) return user
        val email = verifiedPrimaryEmail(request.accessToken.tokenValue) ?: return user
        // GitHub's registration always names it (`cruise.sign-in.github.user-name-attribute`).
        val nameKey = checkNotNull(request.clientRegistration.providerDetails.userInfoEndpoint.userNameAttributeName)
        return DefaultOAuth2User(user.authorities, user.attributes + (ProviderProfile.GITHUB_VERIFIED_EMAIL to email), nameKey)
    }

    /** The person's primary address, when GitHub verified it; null when it did not. */
    private fun verifiedPrimaryEmail(accessToken: String): String? {
        val emails =
            try {
                http
                    .get()
                    .uri(providers.githubEmailsUri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .retrieve()
                    .body<List<Map<String, Any?>>>()
                    .orEmpty()
            } catch (e: RestClientException) {
                logger.warn { "Could not read the GitHub sign-in's addresses: ${e.message}" }
                throw OAuth2AuthenticationException(OAuth2Error("github_emails_unreadable"), e)
            }
        return primaryVerified(emails)
    }

    companion object {
        /**
         * The primary address of GitHub's list (`GET /user/emails`: `email`, `primary`, `verified`) when GitHub verified it;
         * null when it did not, or the list names no primary address.
         */
        fun primaryVerified(emails: List<Map<String, Any?>>): String? =
            emails
                .firstOrNull { it["primary"] == true && it["verified"] == true }
                ?.get("email")
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        private val READ_TIMEOUT: Duration = Duration.ofSeconds(20)
    }
}
