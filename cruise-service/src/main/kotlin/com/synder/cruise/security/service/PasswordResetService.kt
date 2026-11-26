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
 * C.2 #4). The answer is the same for any address. The link sets the password, confirms the address if it was not — the
 * mailbox just proved it — and changes the account's credentials: every token and session made before stops working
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
     * company domain; nothing otherwise.
     */
    @Transactional
    fun forgot(
        email: String,
        clientAddress: String,
    ) {
        val address = AccountCreation.normalized(email)
        limits.forgot(address, clientAddress)
        if (!allowedEmailDomains.allows(address) || companyDomains.isCompanyAddress(address)) return
        val user = users.findAllByEmailInAnyCase(address).firstOrNull() ?: return
        if (!user.enabled) return
        val issued = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)
        delivery.send(messages.reset(user.email, issued.token))
    }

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
