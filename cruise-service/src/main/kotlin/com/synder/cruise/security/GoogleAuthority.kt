package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.DomainLists
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Whether Google vouches for the address of a Google sign-in: Google is authoritative for an address
 * only where its documentation says so (developers.google.com/identity/gsi/web/guides/verify-google-id-token) — an address
 * it has verified (`email_verified`) of a Google Workspace account (`hd` present: a Workspace takes a domain only by proving
 * it in DNS), or of one of Google's consumer domains ([PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS], Gmail's). For any
 * other address `email_verified` says only that the address was verified once, when the Google account was made — not
 * whose mailbox it is now. Until an account is bound to Google's own id, a sign-in Google does not vouch for signs into no
 * account, makes none and takes none over.
 *
 * The consumer domains are read fresh on every call (the settings' cache is forgotten on every save) and fail shut: unset,
 * empty or unreadable is no domain at all, so only Workspace accounts are vouched for.
 */
@Component
class GoogleAuthority(
    private val settings: DeliverySettingsResolver,
) {
    /** The last unreadable value the log was told of, so a bad row is reported once, not on every sign-in. */
    private val reported = AtomicReference<String?>()

    /** Whether Google vouches for [user]'s address: verified, and of a Workspace account or a consumer domain. */
    fun vouches(user: OidcUser): Boolean {
        if (user.emailVerified != true) return false
        val email = user.email ?: return false
        if (!user.idToken.getClaimAsString(HOSTED_DOMAIN).isNullOrBlank()) return true
        return DomainLists.includes(consumerDomains(), email)
    }

    /** Google's consumer domains as set now; none when unset, empty or unreadable. */
    private fun consumerDomains(): List<String> {
        val value = settings.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")
        if (value.isBlank()) return emptyList()
        return DomainLists.parse(value) ?: emptyList<String>().also {
            if (reported.getAndSet(value) != value) {
                logger.warn {
                    "${PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS} is not a JSON array of domains: Google vouches for Workspace accounts only"
                }
            }
        }
    }

    companion object {
        /** The ID token's claim naming the primary domain of the Google Workspace an account belongs to; absent for any other. */
        const val HOSTED_DOMAIN = "hd"
    }
}
