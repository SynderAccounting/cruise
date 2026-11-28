package com.synder.cruise.tenancy

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The company domains ([PlatformSettingKeys.COMPANY_DOMAINS]): email domains whose addresses belong
 * to a company's Google Workspace. The sign-up form makes such an address no account, no link the
 * portal mails sets its password — a password set earlier still signs in — and an invitation to one is accepted with
 * Google alone ([isCompanyAddress]). While sign-up is CLOSED, a Google sign-in from a Workspace whose primary domain is
 * listed may still make an account ([admits]); a listed `hd` is asked for that admission only, not for signing in. Nobody
 * joins an organization by domain: people join one by invitation, or make their own.
 */
@Component
class CompanyDomains(
    private val settings: DeliverySettingsResolver,
) {
    /**
     * Whether [email], shown to be its owner's by [proof], is one of a company domain's people: its domain is on the list,
     * and the Google Workspace it signed in from is a listed domain too (`hd`). Google's word that an address is verified
     * proves the mailbox only for addresses Google hosts; a consumer Google account made long ago with a company address
     * (a former employee's, say) has `email_verified` and no `hd`, and is not admitted. A Workspace names its primary
     * domain in `hd` whichever of its domains the address is on, so both are listed. The sign-up mode asks it.
     */
    fun admits(
        email: String,
        proof: AddressProof,
    ): Boolean {
        val domains = companyDomains()
        if (!DomainLists.includes(domains, email)) return false
        return when (proof) {
            is AddressProof.Google -> proof.hostedDomain?.let { DomainLists.lists(domains, it) } == true
            AddressProof.GitHub, AddressProof.MailedLink -> false
        }
    }

    /**
     * Whether [email] is of a company domain, as the list is set now: a Workspace-managed address whose person signs in with
     * Google, which Forgot password mails no link to. No address is when the list is unset, empty or
     * unreadable.
     */
    fun isCompanyAddress(email: String): Boolean = DomainLists.includes(companyDomains(), email)

    /** The company domains as set now: none when the setting is unset or empty, and none — said in the log — when unreadable. */
    private fun companyDomains(): List<String> {
        val value = settings.getString(PlatformSettingKeys.COMPANY_DOMAINS, "")
        if (value.isBlank()) return emptyList()
        return DomainLists.parse(value)
            ?: emptyList<String>().also {
                logger.warn { "${PlatformSettingKeys.COMPANY_DOMAINS} is not a JSON array of domains: no address is a company's" }
            }
    }
}
