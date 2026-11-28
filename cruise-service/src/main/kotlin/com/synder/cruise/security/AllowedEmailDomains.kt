package com.synder.cruise.security

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Which email domains may sign in to the portal — by Google and by password alike. Both read the same list, so changing the
 * setting changes both.
 *
 * Read from `ALLOWED_EMAIL_DOMAINS`, a comma list (`acme.com,acme.io`) that narrows who may sign in. Unset, or `*`, it
 * narrows nothing: any account may, and the sign-up mode, the invitations and the organizations' company domains decide
 * who gets an account. A domain is matched whole and regardless of case: `@eu.acme.com` is not `@acme.com`. A value that
 * is set but names no domain stops the portal from starting rather than quietly opening it to everyone.
 */
@Component
class AllowedEmailDomains(
    @Value("\${app.allowed-email-domains:}") domains: String,
) {
    private val listed: List<String> = listed(domains)

    /** Nothing set, or `*`: any account may sign in. */
    val anyAccount: Boolean = listed.isEmpty() || ANY in listed

    /** The domains, lower case and without `@`; empty when any account may sign in. */
    val domains: List<String> = if (anyAccount) emptyList() else listed.distinct()

    /** Whether [email] may sign in. */
    fun allows(email: String): Boolean {
        val domain = email.substringAfterLast('@', "").lowercase()
        if (domain.isEmpty()) return false
        return anyAccount || domain in domains
    }

    /** The domains as a person reads them — `@acme.com, @acme.io` — or `any`. */
    fun describe(): String = if (anyAccount) ANY_WORD else domains.joinToString(", ") { "@$it" }

    /** What an address of a domain not let in is told: the domains that are. */
    fun refusal(): String = "Only ${describe()} accounts are allowed"

    companion object {
        const val ANY = "*"
        private const val ANY_WORD = "any"

        /** The configured domains, none when unset — refused when set to none. */
        private fun listed(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            val listed = raw.split(',').map { it.trim().removePrefix("@").lowercase() }.filter { it.isNotEmpty() }
            check(listed.isNotEmpty()) {
                "ALLOWED_EMAIL_DOMAINS is set to \"$raw\", which names no domain — " +
                    "list one or more (acme.com,acme.io), or * to let any account in"
            }
            return listed
        }
    }
}
