package com.synder.cruise.security

import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Which email domains may sign in to the portal — by Google and by password alike. Both read the same list, so changing the
 * setting changes both.
 *
 * Read from `ALLOWED_EMAIL_DOMAINS`, a comma list (`acme.com,acme.io`); unset, no domain at all — nobody signs in, said in
 * the log at startup. No domain is assumed: a server sets the list. In every profile, dev
 * included — what a jar started with no profile runs: a local run is given `*` by its launcher (Gradle's bootRun, the local
 * compose file). A domain is matched whole and regardless of case: `@eu.acme.com` is not `@acme.com`.
 * `*` lets any account in, and only an explicit `*` does: a value that is set but names no domain stops the portal from
 * starting rather than quietly opening it to everyone.
 */
@Component
class AllowedEmailDomains(
    @Value("\${app.allowed-email-domains:}") domains: String,
) {
    private val listed: List<String> = listed(domains)

    /** `*`: any account may sign in. */
    val anyAccount: Boolean = ANY in listed

    /** The domains, lower case and without `@`; empty when any account may sign in. */
    val domains: List<String> = if (anyAccount) emptyList() else listed.distinct()

    /** Whether [email] may sign in. */
    fun allows(email: String): Boolean {
        val domain = email.substringAfterLast('@', "").lowercase()
        if (domain.isEmpty()) return false
        return anyAccount || domain in domains
    }

    init {
        if (listed.isEmpty()) {
            logger.warn {
                "ALLOWED_EMAIL_DOMAINS is not set: no account may sign in. Set it — a comma list of domains, or *"
            }
        }
    }

    /** The domains as a person reads them — `@acme.com, @acme.io` — `any`, or `no` while none is set. */
    fun describe(): String =
        when {
            anyAccount -> ANY_WORD
            domains.isEmpty() -> NONE_WORD
            else -> domains.joinToString(", ") { "@$it" }
        }

    /** What an address of a domain not let in is told: the domains that are, or that none is yet. */
    fun refusal(): String =
        if (!anyAccount &&
            domains.isEmpty()
        ) {
            "No account may sign in yet: this portal allows no email domain"
        } else {
            "Only ${describe()} accounts are allowed"
        }

    companion object {
        const val ANY = "*"
        private const val ANY_WORD = "any"
        private const val NONE_WORD = "no"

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
