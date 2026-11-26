package com.synder.cruise.security.service

import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.AddressProof
import com.synder.cruise.tenancy.CompanyDomains
import java.time.Instant
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The accounts a sign-in through a service comes to — Google's, GitHub's, or Atlassian's once its mailed link is opened:
 * the account of the address ([existing]), a new one where the sign-up mode lets one be made ([create]), and the
 * pre-hijack rule for an account whose address was never confirmed ([confirmAddress]). One place for the three, so every
 * service is held to the rules Google's sign-in was.
 */
@Component
class SignInAccounts(
    private val userRepository: UserRepository,
    private val roleRepository: RoleRepository,
    private val signUpSettings: SignUpSettings,
    private val companyDomains: CompanyDomains,
    private val openInvitations: OpenInvitations,
    private val events: ApplicationEventPublisher,
    private val userIdentitiesService: UserIdentitiesService,
) {
    /** The account of [email] in any case — no two accounts differ in case alone; null when it has none. */
    fun existing(email: String): User? = userRepository.findByEmail(email) ?: userRepository.findAllByEmailInAnyCase(email.trim()).singleOrNull()

    /**
     * Whether a sign-in proven by [proof] may make a new account of [email] now: any mode but CLOSED; while CLOSED, only a
     * company domain's person signed in from its Workspace ([CompanyDomains.admits]) or an address with an open invitation
     * ([OpenInvitations.existFor]).
     */
    fun mayCreate(
        email: String,
        proof: AddressProof,
    ): Boolean = signUpSettings.mode() != SignupMode.CLOSED || companyDomains.admits(email, proof) || openInvitations.existFor(email)

    /**
     * A new account of [email], made by [provider] — its address stored trimmed and in lower case, and confirmed: the service
     * or the mailed link proved it — when the sign-up mode lets one be made ([mayCreate]); null when it does not.
     */
    fun create(
        email: String,
        firstName: String?,
        lastName: String?,
        provider: AuthProvider,
        proof: AddressProof,
    ): User? {
        if (!mayCreate(email, proof)) {
            logger.info { "${provider.name} sign-in of $email refused: it has no account, and sign-up is closed" }
            return null
        }
        val userRole =
            roleRepository.findByName(Roles.USER)
                ?: throw IllegalStateException("Default role ${Roles.USER} not found")
        val user =
            User(
                email = email.trim().lowercase(),
                password = null,
                firstName = firstName,
                lastName = lastName,
                enabled = true,
                authProvider = provider,
                emailVerifiedAt = Instant.now(),
            )
        user.roles.add(userRole)
        userRepository.save(user)
        logger.info { "Created ${provider.name} user: ${user.email}" }
        return user
    }

    /**
     * The pre-hijack rule: [user]'s address was never confirmed — whoever made the account chose it, with "Add
     * person" or by the sign-up form — and its owner has just proved it, through [how]. The account becomes theirs: a password
     * someone else set is cleared, the credentials change ends every token made with it, and the GitHub and Atlassian links
     * that someone may have made are dropped. Then the address is confirmed.
     * An account confirmed already — meanwhile too — is left as it is. Written column by column, never the whole row read
     * before, so a disable or a profile saved meanwhile stands.
     */
    fun confirmAddress(
        user: User,
        how: String,
    ) {
        if (user.emailVerifiedAt != null) return
        val now = Instant.now()
        if (user.password == null) {
            userRepository.confirmAddress(user.id!!, now)
        } else if (userRepository.takeOverUnconfirmed(user.id!!, now) == 1) {
            logger.warn { "$how sign-in of ${user.email} took over an account whose address was never confirmed: its password is cleared" }
            userIdentitiesService.dropServiceLinks(user.id!!)
            events.publishEvent(MemberAccessLost(user.email))
        }
    }
}
