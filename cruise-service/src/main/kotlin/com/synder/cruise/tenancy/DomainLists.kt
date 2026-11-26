package com.synder.cruise.tenancy

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The value of [PlatformSettingKeys.COMPANY_DOMAINS]: a JSON array of email domains, such as `["acme.com"]`, whose
 * addresses are their Google Workspace's ([CompanyDomains]); a domain is matched whole and in any case, as
 * [AllowedEmailDomains] matches its own. A value that is no such array is refused when it is saved ([validate]); one
 * written some other way lists no domain ([parse] answers null for it).
 *
 * [PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS] — Google's consumer domains ([com.synder.cruise.security.GoogleAuthority])
 * — is the same kind of list, read and checked the same way.
 */
@Component
class DomainLists : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        val example = EXAMPLES[key]
        if (example == null || value.isBlank()) return value
        val domains = parse(value) ?: throw IllegalArgumentException("$key is a JSON array of email domains, such as $example")
        val invalid = domains.firstOrNull { !DOMAIN.matches(it) }
        require(invalid == null) { "$key: \"$invalid\" is not an email domain, such as acme.com" }
        return value
    }

    companion object {
        /** The settings that are lists of email domains, each with a value it might hold. */
        private val EXAMPLES =
            mapOf(
                PlatformSettingKeys.COMPANY_DOMAINS to """["acme.com"]""",
                PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS to """["gmail.com"]""",
                // Host names, checked as domains are: a GitHub host has two labels or more and no wildcard.
                PlatformSettingKeys.GITHUB_TOKEN_HOSTS to """["github.com", "api.github.com"]""",
            )
        private val mapper = ObjectMapper()

        /** A domain name of two labels or more: letters, digits and inner hyphens, no `@` and no wildcard. */
        private val DOMAIN = Regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

        /** The domains of [value] — a JSON array of strings — trimmed, without a leading `@` and in lower case; null when it is anything else. */
        fun parse(value: String): List<String>? {
            val node =
                try {
                    mapper.readTree(value)
                } catch (_: Exception) {
                    return null
                }
            if (node == null || !node.isArray || !node.all { it.isTextual }) return null
            return node.map {
                it
                    .asText()
                    .trim()
                    .removePrefix("@")
                    .lowercase()
            }
        }

        /** Whether [domain] — a domain itself, such as a Google Workspace's `hd` — is one of [domains], whole and in any case. */
        fun lists(
            domains: List<String>,
            domain: String,
        ): Boolean {
            val wanted = domain.trim().removePrefix("@").lowercase()
            return wanted.isNotEmpty() && wanted in domains
        }

        /** Whether [email]'s domain is one of [domains], whole and in any case. */
        fun includes(
            domains: List<String>,
            email: String,
        ): Boolean {
            val domain = email.trim().substringAfterLast('@', "").lowercase()
            return domain.isNotEmpty() && domain in domains
        }
    }
}
