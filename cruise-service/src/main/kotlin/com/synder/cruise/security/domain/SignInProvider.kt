package com.synder.cruise.security.domain

/**
 * A service the portal signs people in with. [registrationId] is Spring's name of its OAuth client — the path
 * `/oauth2/authorization/{registrationId}` and the callback `/login/oauth2/code/{registrationId}`; [accountProvider] what an
 * account it makes records in `users.auth_provider`.
 */
enum class SignInProvider(
    val registrationId: String,
    val accountProvider: AuthProvider,
    /** How pages and messages name it. */
    val title: String,
) {
    GOOGLE("google", AuthProvider.GOOGLE, "Google"),
    GITHUB("github", AuthProvider.GITHUB, "GitHub"),
    ATLASSIAN("atlassian", AuthProvider.ATLASSIAN, "Atlassian"),
    ;

    companion object {
        /** The provider of Spring's registration [registrationId]; null for one the portal does not know. */
        fun ofRegistration(registrationId: String?): SignInProvider? = entries.firstOrNull { it.registrationId == registrationId }

        /** The provider a path names (`github`, `GITHUB`); null for anything else. */
        fun ofPath(value: String): SignInProvider? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}
