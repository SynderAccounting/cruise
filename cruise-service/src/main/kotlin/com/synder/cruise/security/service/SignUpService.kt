package com.synder.cruise.security.service

import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserEmailToken
import com.synder.cruise.security.dto.SignUpRequest
import com.synder.cruise.security.dto.VerifyEmailResponse
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.CompanyDomains
import java.time.Instant
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * Accounts made by the sign-up form, and the confirmation of their address.
 *
 * A sign-up answers the same whether or not the address has an account (no enumeration): a new address becomes an
 * unconfirmed LOCAL account with platform role USER and no password and is mailed its confirmation link; a known one, in
 * any case, changes nothing and is mailed "You already have a Cruise account". The link sets the password ([verify]), so
 * it is chosen by whoever reads the mailbox, never by a stranger who typed the address, and nobody signs in before the
 * address is confirmed. Neither signing up nor the link joins an organization: the link only proves someone reads the
 * mailbox, which an outsider may (a group's or a helpdesk's address); people join by invitation or make their own.
 *
 * A company domain's address belongs to its Google Workspace: the form makes it no account (it answers as for a known
 * address and mails a hint to continue with Google), and no link is mailed to it or sets its password. Mail leaves after
 * the commit ([EmailDelivery]); with sending off the answers are the same and tokens are kept, so Resend works once it is on.
 */
@Service
class SignUpService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val passwordEncoder: PasswordEncoder,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val signUpSettings: SignUpSettings,
    private val limits: SignUpLimits,
    private val tokens: EmailTokens,
    private val delivery: EmailDelivery,
    private val messages: EmailMessages,
    private val companyDomains: CompanyDomains,
    private val events: ApplicationEventPublisher,
    private val openInvitations: OpenInvitations,
    transactionManager: PlatformTransactionManager,
    private val userIdentitiesService: UserIdentitiesService,
) {
    private val transactions = TransactionTemplate(transactionManager)

    /**
     * Refused while sign-up is CLOSED (403) unless the form carries the token of an open invitation of this very address (one
     * naming none is refused the same, and the attempt is counted before the token is looked up); for an address
     * `ALLOWED_EMAIL_DOMAINS` does not admit (403); and past the limits (429). Answers the address trimmed and in lower case.
     */
    fun signUp(
        request: SignUpRequest,
        clientAddress: String,
    ): String {
        val email = AccountCreation.normalized(request.email)
        val closed = signUpSettings.mode() == SignupMode.CLOSED
        if (closed) {
            if (request.invitationToken.isNullOrBlank()) throw AccountRefusal.signUpClosed()
            limits.signUp(email, clientAddress)
            if (!openInvitations.admits(request.invitationToken, email)) throw AccountRefusal.signUpClosed()
        }
        if (!allowedEmailDomains.allows(email)) throw AccountRefusal.domainNotAllowed(allowedEmailDomains)
        if (!closed) limits.signUp(email, clientAddress)
        if (companyDomains.isCompanyAddress(email)) {
            logger.info { "Sign-up of $email, a company domain's address: no account, a hint to continue with Google" }
            delivery.send(messages.continueWithGoogle(email))
            return email
        }
        val name = displayName(request.name)
        val issued = if (users.findAllByEmailInAnyCase(email).isEmpty()) create(email, name) else null
        if (issued != null) {
            logger.info { "Signed up: $email, not verified yet" }
            delivery.send(messages.verify(email, issued.token))
        } else {
            users.findAllByEmailInAnyCase(email).firstOrNull()?.let { delivery.send(messages.alreadyRegistered(it.email)) }
        }
        return email
    }

    /**
     * A new link only for an enabled, unconfirmed account of no company domain, its older links spent. Anyone else gets
     * nothing, and the same answer.
     */
    @Transactional
    fun resend(email: String) {
        val address = AccountCreation.normalized(email)
        limits.resend(address)
        if (!allowedEmailDomains.allows(address) || companyDomains.isCompanyAddress(address)) return
        val user = users.findAllByEmailInAnyCase(address).firstOrNull() ?: return
        if (!user.enabled || user.emailVerifiedAt != null) return
        val issued = tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL, spendOlder = true)
        delivery.send(messages.verify(user.email, issued.token))
    }

    /**
     * Confirms the link's address and sets the [password] the mailbox's owner chose on its page. Once: the link is spent, and
     * the page posts nothing until the person sends it, so a mail scanner opening the link confirms nothing. A password the
     * account had ("Add person") is replaced and every earlier session ends ([com.synder.cruise.security.jwt.CredentialsVersion]);
     * an address already confirmed keeps its password (ALREADY_VERIFIED). Refused: an unknown token (400), an expired or used
     * one for an unconfirmed address (410), a password the rules refuse (400, checked before the link is spent), and any link
     * of a company domain's address (410, pointing to Google). It joins no organization.
     */
    @Transactional
    fun verify(
        token: String,
        password: String,
        clientAddress: String,
    ): VerifyEmailResponse {
        limits.submit(clientAddress)
        val found = tokens.lookup(token, EmailTokenPurpose.VERIFY_EMAIL)
        val link =
            when (found) {
                EmailTokenLookup.Unknown -> throw AccountRefusal.tokenInvalid()
                is EmailTokenLookup.Closed -> found.token
                is EmailTokenLookup.Open -> found.token
            }
        if (companyDomains.isCompanyAddress(link.email)) throw AccountRefusal.useGoogle()
        val open = (found as? EmailTokenLookup.Open)?.token ?: return alreadyOrExpired(link)
        PasswordRules.requireValid(password)
        val hash = requireNotNull(passwordEncoder.encode(password))
        if (!tokens.spend(open)) return alreadyOrExpired(open)
        val user = users.findById(open.userId).orElse(null) ?: throw AccountRefusal.tokenInvalid()
        if (!user.enabled || !open.email.equals(user.email, ignoreCase = true)) throw AccountRefusal.tokenExpired()
        if (user.emailVerifiedAt != null) return VerifyEmailResponse(ALREADY_VERIFIED, user.email)
        val now = Instant.now()
        // Column by column, never the row read above, so a disable or a profile saved meanwhile stands. Confirming first: a
        // request that finds the address confirmed meanwhile (by Google or a reset) changes nothing.
        if (users.confirmAddress(user.id!!, now) == 0) return VerifyEmailResponse(ALREADY_VERIFIED, user.email)
        users.changePassword(user.id!!, hash, now)
        // Drops the GitHub and Atlassian links whoever held the account before may have made.
        userIdentitiesService.dropServiceLinks(user.id!!)
        // The sessions of a password it had (a manager's) end with the version; their live connections close once this commits.
        events.publishEvent(MemberAccessLost(user.email))
        logger.info { "Verified: ${user.email}, with the password chosen on its link's page; its tokens made before now are refused" }
        return VerifyEmailResponse(VERIFIED, user.email)
    }

    /** A spent or expired [token]: harmless when its address is confirmed by now (ALREADY_VERIFIED), else expired (410). */
    private fun alreadyOrExpired(token: UserEmailToken): VerifyEmailResponse {
        val user = users.findById(token.userId).orElse(null)
        if (user?.emailVerifiedAt != null && token.email.equals(user.email, ignoreCase = true)) {
            return VerifyEmailResponse(ALREADY_VERIFIED, user.email)
        }
        throw AccountRefusal.tokenExpired()
    }

    /**
     * A new account with no password and its first link, in one transaction. Null when the address was taken meanwhile or,
     * logged as an error, the database refused it otherwise: answered as a known address, never a 500 that would tell a new
     * address apart.
     */
    private fun create(
        email: String,
        name: String,
    ): IssuedEmailToken? =
        try {
            transactions.execute {
                val (first, last) = nameParts(name)
                val user = User(email = email, firstName = first, lastName = last, authProvider = AuthProvider.LOCAL)
                user.roles.add(roles.findByName(Roles.USER) ?: throw IllegalStateException("Default role ${Roles.USER} not found"))
                val saved = users.saveAndFlush(user)
                tokens.issue(saved.id!!, saved.email, EmailTokenPurpose.VERIFY_EMAIL)
            }
        } catch (e: DataIntegrityViolationException) {
            if (!AccountCreation.isAddressTaken(e)) {
                logger.error(e) { "Sign-up of $email refused by the database for something other than its address: answered as a known address" }
            }
            null
        }

    companion object {
        const val VERIFIED = "VERIFIED"
        const val ALREADY_VERIFIED = "ALREADY_VERIFIED"

        /** [name] as one line: its words, one space apart. */
        fun displayName(name: String): String =
            name
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .joinToString(" ")

        /** [name]'s first word as the first name, the rest (if any) as the last name. */
        fun nameParts(name: String): Pair<String?, String?> {
            val words = displayName(name)
            if (words.isEmpty()) return null to null
            return words.substringBefore(' ') to words.substringAfter(' ', "").ifEmpty { null }
        }
    }
}
