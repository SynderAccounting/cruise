package com.synder.cruise.security.service

import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.CompanyDomains
import java.time.Instant
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * "Forgot password?" and the reset link. A reset link (an hour) goes to an enabled account of the
 * address typed — a Google-only account included, which may set a password this way — but never to an address of a company
 * domain ([CompanyDomains.isCompanyAddress]): those people are their Google Workspace's and sign in with Google, and a
 * mailbox an outsider can read — a group's, a helpdesk's — must not set their password (the "ticket trick", spec Appendix
 * C.2 #4); such an address is mailed the way in with Google instead, with an account or without. The page answers the
 * same for any address; the log says what was sent, or why nothing was. The link sets the password, confirms the address
 * if it was not — the mailbox just proved it — and changes the account's credentials: every token and session made before
 * stops working
 * ([com.synder.cruise.security.jwt.CredentialsVersion]), the person's live connections close, and the account's
 * other reset links are spent. It joins no organization: a mailbox an outsider may read proves nothing more. The token is spent only by a password the
 * rules take, so a link opened by a mail scanner, or a refused
 * password, burns nothing.
 */
@Service
class PasswordResetService(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val limits: SignUpLimits,
    private val tokens: EmailTokens,
    private val delivery: EmailDelivery,
    private val messages: EmailMessages,
    private val companyDomains: CompanyDomains,
    private val events: ApplicationEventPublisher,
    /** The account's Google sign-in binding, let go by a reset ([UserIdentitiesService.googleSubjectOf]); null only in hand-built tests. */
    private val userIdentitiesService: UserIdentitiesService? = null,
) {
    /**
     * Sends a reset link for [email], typed from [clientAddress], when an enabled account has the address and it is of no
     * company domain; a company domain's address, with an account or without, is sent the way in with Google instead, and any
     * other nothing. The page answers the same for every address; the log says what went out, or why nothing did.
     */
    @Transactional
    fun forgot(
        email: String,
        clientAddress: String,
    ) {
        val address = AccountCreation.normalized(email)
        limits.forgot(address, clientAddress)
        if (!allowedEmailDomains.allows(address)) return nothingSent(address, "ALLOWED_EMAIL_DOMAINS does not let it in")
        if (companyDomains.isCompanyAddress(address)) {
            logger.info { "Password reset asked for $address, a company domain's address: no link, a hint to sign in with Google" }
            delivery.send(messages.resetWithGoogle(address))
            return
        }
        val user = users.findAllByEmailInAnyCase(address).firstOrNull() ?: return nothingSent(address, "no account has it")
        if (!user.enabled) return nothingSent(address, "its account is disabled")
        val issued = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)
        logger.info { "Password reset asked for $address: a link goes to its account" }
        delivery.send(messages.reset(user.email, issued.token))
    }

    /** Why a reset asked for [address] mails nothing — for the log alone: the page answers as it does for any address. */
    private fun nothingSent(
        address: String,
        why: String,
    ) = logger.info { "Password reset asked for $address: nothing sent — $why" }

    /**
     * Sets [password] on the account of the reset link's [token], submitted from [clientAddress]; answers its address.
     * Refused: an unknown token (400), an expired or used one (410), a password the rules refuse (400 — the link still works),
     * and any link of a company domain's address — one mailed before its domain was listed included: its account is its
     * Google Workspace's alone (410, pointing to Google), and the link changes nothing.
     */
    @Transactional
    fun reset(
        token: String,
        password: String,
        clientAddress: String,
    ): String {
        limits.submit(clientAddress)
        val found = tokens.lookup(token, EmailTokenPurpose.RESET_PASSWORD)
        val link =
            when (found) {
                EmailTokenLookup.Unknown -> throw AccountRefusal.tokenInvalid()
                is EmailTokenLookup.Closed -> found.token
                is EmailTokenLookup.Open -> found.token
            }
        if (companyDomains.isCompanyAddress(link.email)) throw AccountRefusal.useGoogle()
        val open = (found as? EmailTokenLookup.Open)?.token ?: throw AccountRefusal.tokenExpired()
        PasswordRules.requireValid(password)
        val hash = requireNotNull(passwordEncoder.encode(password))
        if (!tokens.spend(open)) throw AccountRefusal.tokenExpired()
        val user = users.findById(open.userId).orElse(null) ?: throw AccountRefusal.tokenInvalid()
        if (!user.enabled || !open.email.equals(user.email, ignoreCase = true)) throw AccountRefusal.tokenExpired()
        val now = Instant.now()
        // Column by column, never the whole row read above, so a disable or a profile saved meanwhile stands. The address
        // is confirmed if it was not: the mailbox just proved it.
        users.changePassword(user.id!!, hash, now)
        users.confirmAddress(user.id!!, now)
        tokens.spendOpen(user.id!!, EmailTokenPurpose.RESET_PASSWORD)
        // The mailbox just proved the address: the next Google sign-in binds whichever Google account holds it now.
        userIdentitiesService?.unlink(user.id!!, SignInProvider.GOOGLE)
        // Its sessions end with the version; its live connections close once this commits.
        events.publishEvent(MemberAccessLost(user.email))
        logger.info { "Password reset: ${user.email}; its tokens made before now are refused" }
        return user.email
    }
}
