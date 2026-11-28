package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.service.ProviderUserService
import org.springframework.security.oauth2.core.user.OAuth2User

/**
 * Who a GitHub or Atlassian sign-in says the person is: the service's own id of them ([subject]), what it calls them
 * ([name] — the GitHub login, the Atlassian address), the address it gave ([email]) and whether the service vouches for
 * that address ([emailVouched]: GitHub's verified primary address yes, Atlassian's never — its profile does not say).
 */
data class ProviderProfile(
    val provider: SignInProvider,
    val subject: String,
    val name: String?,
    val email: String?,
    val emailVouched: Boolean,
    val firstName: String?,
    val lastName: String?,
) {
    companion object {
        /** The attribute [ProviderUserService] adds to a GitHub sign-in: its primary address, when GitHub verified it. */
        const val GITHUB_VERIFIED_EMAIL = "cruise_verified_email"

        /**
         * [user] of [provider]'s sign-in as a profile. GitHub's numeric `id` and `login`, and its verified primary address only
         * — the public `email` of its profile is whatever the person typed there; Atlassian's `account_id`, `email` and `name`.
         */
        fun of(
            provider: SignInProvider,
            user: OAuth2User,
        ): ProviderProfile {
            val attributes = user.attributes

            fun text(key: String): String? = attributes[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val (first, last) = names(text("name"))
            return when (provider) {
                SignInProvider.GITHUB -> {
                    val email = text(GITHUB_VERIFIED_EMAIL)
                    ProviderProfile(provider, requireNotNull(text("id")) { "GitHub sent no id" }, text("login"), email, email != null, first, last)
                }

                SignInProvider.ATLASSIAN -> {
                    val email = text("email")
                    ProviderProfile(provider, requireNotNull(text("account_id")) { "Atlassian sent no account_id" }, email, email, false, first, last)
                }

                SignInProvider.GOOGLE -> throw IllegalArgumentException("Google's sign-in has a handler of its own")
            }
        }

        /** "Ada Lovelace" as a first and a last name; one word is a first name alone. */
        private fun names(full: String?): Pair<String?, String?> {
            val words = full?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()
            if (words.isEmpty()) return null to null
            return words.first().take(NAME_LENGTH) to
                words
                    .drop(1)
                    .joinToString(" ")
                    .takeIf { it.isNotEmpty() }
                    ?.take(NAME_LENGTH)
        }

        /** `users.first_name` and `last_name` are varchar(100). */
        private const val NAME_LENGTH = 100
    }
}
