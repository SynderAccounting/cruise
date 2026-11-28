package com.synder.cruise.security

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * The OAuth clients of the services the portal signs in with: `cruise.sign-in.google`, `cruise.sign-in.github` and
 * `cruise.sign-in.atlassian` in `application.yml`, each with its own client id and secret from the environment. A service
 * whose client id is unset is simply not offered — the portal starts without it. GitHub's and Atlassian's addresses live in
 * the configuration, not in code (the external-API rule), so a service that moves its endpoints needs no release; Google's
 * are Spring Security's own.
 */
@ConfigurationProperties("cruise.sign-in")
data class SignInProviderProperties(
    val google: GoogleClient = GoogleClient(),
    val github: ProviderClient = ProviderClient(),
    val atlassian: ProviderClient = ProviderClient(),
) {
    /** Google's client: its id and secret alone, for Google's addresses, scopes and the rest are Spring Security's own. */
    data class GoogleClient(
        val clientId: String = "",
        val clientSecret: String = "",
    ) {
        val configured: Boolean get() = clientId.isNotBlank()
    }

    data class ProviderClient(
        val clientId: String = "",
        val clientSecret: String = "",
        val authorizationUri: String = "",
        val tokenUri: String = "",
        val userInfoUri: String = "",
        /** The attribute of the user-info answer that is the service's id of the person. */
        val userNameAttribute: String = "",
        val scopes: List<String> = emptyList(),
        /** Query parameters the service wants on its authorization request (Atlassian: `audience`, `prompt`). */
        val authorizationParameters: Map<String, String> = emptyMap(),
        /** GitHub only: where the account's addresses are read, which say which of them GitHub verified. */
        val emailsUri: String = "",
    ) {
        val configured: Boolean get() = clientId.isNotBlank()
    }
}
