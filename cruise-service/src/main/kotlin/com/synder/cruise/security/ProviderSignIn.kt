package com.synder.cruise.security

import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.SignInAccounts
import com.synder.cruise.security.service.UserIdentitiesService
import com.synder.cruise.tenancy.AddressProof
import com.synder.cruise.tenancy.CompanyDomains
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a sign-in through GitHub or Atlassian comes to, in order:
 * 1. A linked service account signs in to its Cruise account while that is enabled and `ALLOWED_EMAIL_DOMAINS` allows it.
 * 2. Otherwise only an address the service vouches for links or makes an account by itself. GitHub's verified primary
 *    address is held to Google's rules: the address's account gets GitHub linked and its owner a message, the pre-hijack
 *    rule takes over an account never confirmed, and a new address makes an account as the sign-up mode allows. GitHub
 *    without a verified primary address is refused (`github_unverified`).
 * 3. Atlassian does not say whether it verified the address, so its sign-in waits for a link mailed there and opened in the
 *    same browser ([confirm]). The answer is "check your email" whether or not the address has an account, so the page
 *    tells nobody which addresses do; with email off the portal cannot ask (`cannot_confirm_email`).
 *
 * A company domain's address belongs to its Google Workspace: GitHub's or Atlassian's word for it (maybe years old, a former
 * employee's) signs into no account and makes none (`use_google`). Its people sign in with Google and link a service from
 * My Profile ([link]), which needs the account's own address confirmed, so whoever held an account before its owner took
 * it over cannot have left a way in behind.
 */
@Component
class ProviderSignIn(
    private val userIdentitiesService: UserIdentitiesService,
    private val accounts: SignInAccounts,
    private val users: UserRepository,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val emailSettings: EmailSettings,
    private val intents: SignInIntents,
    private val mail: EmailDelivery,
    private val messages: EmailMessages,
    private val limits: SignUpLimits,
    private val companyDomains: CompanyDomains,
) {
    sealed interface Outcome {
        data class SignedIn(
            val user: User,
        ) : Outcome

        /** A link was mailed to [maskedEmail]; [nonce] goes into the browser's cookie. */
        data class CheckEmail(
            val maskedEmail: String,
            val nonce: String,
        ) : Outcome

        data class Refused(
            val reason: String,
        ) : Outcome
    }

    fun signIn(
        profile: ProviderProfile,
        clientAddress: String,
    ): Outcome {
        userIdentitiesService.find(profile.provider, profile.subject)?.let { identity ->
            val user = users.findById(identity.userId).orElse(null) ?: return Outcome.Refused(SIGN_IN_FAILED)
            refusalOf(user)?.let { return it }
            userIdentitiesService.used(identity, profile.name)
            return Outcome.SignedIn(user)
        }
        val email = profile.email ?: return Outcome.Refused(if (profile.provider == SignInProvider.GITHUB) GITHUB_UNVERIFIED else NO_EMAIL)
        if (!allowedEmailDomains.allows(email)) return Outcome.Refused(DOMAIN_NOT_ALLOWED)
        if (companyDomains.isCompanyAddress(email)) return Outcome.Refused(USE_GOOGLE)
        return if (profile.emailVouched) vouched(profile, email) else mailLink(profile, email, clientAddress)
    }

    /**
     * An Atlassian sign-in's mailed link opened: [token] with the [nonce] of the browser that asked. Refused as the account
     * endpoints refuse ([AccountRefusal]); otherwise the account to sign in.
     */
    fun confirm(
        token: String,
        nonce: String?,
    ): User {
        val pending = intents.confirmations.redeem(token, nonce) ?: throw AccountRefusal.tokenExpired()
        val profile = pending.profile
        userIdentitiesService.find(profile.provider, profile.subject)?.let { identity ->
            val user = users.findById(identity.userId).orElse(null) ?: throw AccountRefusal.tokenExpired()
            return checked(user)
        }
        if (!allowedEmailDomains.allows(pending.email)) throw AccountRefusal.domainNotAllowed(allowedEmailDomains)
        if (companyDomains.isCompanyAddress(pending.email)) throw AccountRefusal.useGoogle()
        val existing = accounts.existing(pending.email)
        val user =
            existing
                ?: accounts.create(pending.email, profile.firstName, profile.lastName, profile.provider.accountProvider, AddressProof.MailedLink)
                ?: throw AccountRefusal.signUpClosed()
        checked(user)
        // The link proved the mailbox: an account whose address was never confirmed becomes its owner's.
        accounts.confirmAddress(user, profile.provider.title)
        when (userIdentitiesService.link(user.id!!, profile.provider, profile.subject, profile.name)) {
            UserIdentitiesService.Linked.TAKEN -> throw AccountRefusal.tokenExpired()
            UserIdentitiesService.Linked.NEW ->
                if (existing !=
                    null
                ) {
                    mail.send(messages.signInMethodAdded(user.email, profile.provider.title, profile.name))
                }
            UserIdentitiesService.Linked.AS_BEFORE -> Unit
        }
        logger.info { "${profile.provider.title} sign-in of ${user.email} confirmed by its mailed link" }
        return user
    }

    /**
     * Links [profile]'s service account to [intent]'s account (Link in My Profile); null when linked, else the reason:
     * `link_expired` when the account changed meanwhile (disabled, credentials changed), `address_unconfirmed`, or
     * `identity_taken` when another Cruise account has the service account.
     */
    fun link(
        intent: LinkIntent,
        profile: ProviderProfile,
    ): String? {
        if (intent.provider != profile.provider) return LINK_EXPIRED
        val user = users.findById(intent.userId).orElse(null) ?: return LINK_EXPIRED
        val version = users.findCredentialsVersionById(intent.userId)
        if (!user.enabled || version != intent.credentialsVersion) return LINK_EXPIRED
        if (user.emailVerifiedAt == null) return ADDRESS_UNCONFIRMED
        return when (userIdentitiesService.link(intent.userId, profile.provider, profile.subject, profile.name)) {
            UserIdentitiesService.Linked.TAKEN -> IDENTITY_TAKEN
            UserIdentitiesService.Linked.NEW -> {
                mail.send(messages.signInMethodAdded(user.email, profile.provider.title, profile.name))
                logger.info { "${user.email} linked ${profile.provider.title} account ${profile.name ?: profile.subject}" }
                null
            }

            UserIdentitiesService.Linked.AS_BEFORE -> null
        }
    }

    /** GitHub's verified primary address: Google's rules (step 2). */
    private fun vouched(
        profile: ProviderProfile,
        email: String,
    ): Outcome {
        val existing = accounts.existing(email)
        val user =
            existing
                ?: accounts.create(email, profile.firstName, profile.lastName, profile.provider.accountProvider, AddressProof.GitHub)
                ?: return Outcome.Refused(SIGNUP_CLOSED)
        refusalOf(user)?.let { return it }
        accounts.confirmAddress(user, profile.provider.title)
        when (userIdentitiesService.link(user.id!!, profile.provider, profile.subject, profile.name)) {
            UserIdentitiesService.Linked.TAKEN -> return Outcome.Refused(SIGN_IN_FAILED)
            UserIdentitiesService.Linked.NEW ->
                if (existing !=
                    null
                ) {
                    mail.send(messages.signInMethodAdded(user.email, profile.provider.title, profile.name))
                }
            UserIdentitiesService.Linked.AS_BEFORE -> Unit
        }
        return Outcome.SignedIn(user)
    }

    /** Atlassian's address: a link mailed to it, the same answer whoever has it (step 3). */
    private fun mailLink(
        profile: ProviderProfile,
        email: String,
        clientAddress: String,
    ): Outcome {
        if (!emailSettings.deliveryOn()) return Outcome.Refused(CANNOT_CONFIRM_EMAIL)
        // Counted as a sign-up is: whoever can sign in to the service could otherwise mail any address over and over.
        limits.signUp(email, clientAddress)
        val issued = intents.confirmations.issue(PendingConfirmation(profile, email.trim().lowercase()))
        mail.send(messages.confirmSignIn(email.trim().lowercase(), issued.value, profile.provider.title, SignInIntents.CONFIRMATION_TTL))
        logger.info { "${profile.provider.title} sign-in of $email: a link to confirm it was mailed" }
        return Outcome.CheckEmail(masked(email), issued.nonce)
    }

    private fun refusalOf(user: User): Outcome.Refused? =
        when {
            !allowedEmailDomains.allows(user.email) -> Outcome.Refused(DOMAIN_NOT_ALLOWED)
            !user.enabled -> Outcome.Refused(DISABLED)
            else -> null
        }

    private fun checked(user: User): User {
        if (!allowedEmailDomains.allows(user.email)) throw AccountRefusal.domainNotAllowed(allowedEmailDomains)
        if (!user.enabled) throw AccountRefusal(HttpStatus.FORBIDDEN, ACCOUNT_DISABLED, "Your account is disabled. Contact your manager.")
        return user
    }

    companion object {
        const val SIGN_IN_FAILED = "sign_in_failed"
        const val NO_EMAIL = "no_email"
        const val GITHUB_UNVERIFIED = "github_unverified"
        const val DOMAIN_NOT_ALLOWED = "domain_not_allowed"
        const val SIGNUP_CLOSED = "signup_closed"
        const val DISABLED = "disabled"
        const val CANNOT_CONFIRM_EMAIL = "cannot_confirm_email"
        const val LINK_EXPIRED = "link_expired"
        const val IDENTITY_TAKEN = "identity_taken"
        const val ADDRESS_UNCONFIRMED = "address_unconfirmed"
        const val USE_GOOGLE = "use_google"

        /** The refusal's code of a disabled account's mailed link. */
        const val ACCOUNT_DISABLED = "ACCOUNT_DISABLED"

        /** "a•••@acme.example": enough for the person to know which mailbox to open, not the address for whoever sees the page. */
        fun masked(email: String): String {
            val at = email.lastIndexOf('@')
            if (at <= 0) return "your address"
            return email.first() + "•••" + email.substring(at)
        }
    }
}
