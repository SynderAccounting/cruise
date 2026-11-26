package com.synder.cruise.security.service

import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.AuthResponse
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.MembershipSummary
import com.synder.cruise.security.dto.Onboarding
import com.synder.cruise.security.dto.OrganizationSummary
import com.synder.cruise.security.dto.ProjectSummary
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.dto.UserResponse
import com.synder.cruise.security.jwt.CredentialsVersion
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.service.Membership
import com.synder.cruise.tenancy.service.TenantAccessService
import mu.KotlinLogging
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

@Service
class AuthService(
    private val userRepository: UserRepository,
    private val jwtTokenProvider: JwtTokenProvider,
    private val authenticationManager: AuthenticationManager,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val tenantAccessService: TenantAccessService,
    private val signUpSettings: SignUpSettings,
    private val openInvitations: OpenInvitations,
    private val organizationCreation: OrganizationCreationRule,
    /** "Last active": stamped wherever this service issues tokens — a sign-in, the CLI's code, a refresh. */
    private val lastSeen: LastSeen,
    /** Refresh tokens used once, their sessions ended by signing out. */
    private val refreshSessionsService: RefreshSessionsService,
) {
    /**
     * Signs [request]'s person in by password. The address may be typed in any case ([AppUserDetailsService]); both tokens
     * are made for the account's stored address — the refresh token was made for the address as typed, which a refresh
     * then looked up exactly and did not find — at the credentials version the sign-in read ([tokensFor]).
     */
    fun login(request: LoginRequest): AuthResponse {
        validateEmailDomain(request.email)
        val authentication =
            authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken(request.email, request.password),
            )
        return tokensFor(authentication.principal as UserDetails)
    }

    fun refresh(request: RefreshTokenRequest): AuthResponse {
        require(jwtTokenProvider.validateToken(request.refreshToken)) { "Invalid refresh token" }
        require(jwtTokenProvider.getTokenType(request.refreshToken) == "refresh") { "Not a refresh token" }

        val email = jwtTokenProvider.getEmailFromToken(request.refreshToken)
        val user =
            userRepository.findByEmail(email)
                ?: throw IllegalArgumentException("User not found")
        require(user.enabled) { "User is disabled" }
        // ALLOWED_EMAIL_DOMAINS is the outer filter of every way in, and the emergency brake: an
        // account of a domain it no longer lets in renews no session.
        validateEmailDomain(user.email)
        // A change of the account's credentials ends every session made before it: their
        // refresh tokens with them.
        require(CredentialsVersion.stands(jwtTokenProvider.credentialsVersion(request.refreshToken), user.credentialsVersion)) {
            "This session ended when the account's credentials changed: sign in again"
        }

        val refreshToken = refreshSessionsService.rotate(request.refreshToken, email, user.credentialsVersion)
        return pairOf(email, user.credentialsVersion, refreshToken).also { lastSeen.stamp(user.email) }
    }

    /** Signing out ([RefreshSessionsService.signOut]): [refreshToken]'s session ends on the server, not only in the browser. */
    fun signOut(refreshToken: String) {
        refreshSessionsService.signOut(refreshToken)
    }

    /**
     * A new pair of tokens for [user] — the signed-in person's account, by its stored address — at the credentials version
     * it was read at: what a sign-in answers, and what the CLI page's one-time code carries.
     */
    fun tokensFor(user: UserDetails): AuthResponse =
        pairOf(user.username, (user as? PortalUserDetails)?.credentialsVersion ?: 0).also { lastSeen.stamp(user.username) }

    /** Both tokens of [email] at [credentialsVersion]; the refresh token [refreshToken] when a refresh made it, else a new sign-in's. */
    private fun pairOf(
        email: String,
        credentialsVersion: Int,
        refreshToken: String? = null,
    ) = AuthResponse(
        accessToken = jwtTokenProvider.generateAccessToken(email, credentialsVersion),
        refreshToken = refreshToken ?: refreshSessionsService.signIn(email, credentialsVersion),
    )

    /**
     * Who [email] is to the request that asks: its [roles], the organization it ran in and its projects, every organization of
     * the person's with theirs, its project, whether its address is confirmed, the open invitations to it, whether they may
     * create an organization now ([OrganizationCreationRule]), and — for a person in no organization — what they are waiting
     * for ([onboardingOf]).
     *
     * The organization it ran in is its tenant's; a request run as nobody — every organization of theirs not active — has
     * none, and is told of the organization of the project they opened last, else of their oldest.
     */
    @Transactional(readOnly = true)
    fun getCurrentUser(
        email: String,
        roles: Collection<String>,
    ): UserResponse {
        val user =
            userRepository.findByEmail(email)
                ?: throw IllegalArgumentException("User not found")
        val held = tenantAccessService.membershipsOf(email)
        val tenantOrg = TenantContext.get()?.orgId
        val current =
            held.find { it.organization.id == tenantOrg }
                ?: held.find { membership -> membership.projects.any { it.project.id == user.lastProjectId } }
                ?: held.firstOrNull()
        // A confirmed person is told of the open invitations to their address — a member too — but not of those of an
        // organization they belong to already. An address not confirmed reads nothing more.
        val invitations =
            if (user.emailVerifiedAt != null) {
                openInvitations.of(user.email, except = held.mapTo(mutableSetOf()) { it.organization.id!! })
            } else {
                emptyList()
            }
        val activeMember = held.any { it.organization.status == OrganizationStatus.ACTIVE }
        val mayCreate = organizationCreation.refusal(user, activeMember) == null
        return UserResponse(
            id = user.id.toString(),
            email = user.email,
            firstName = user.firstName,
            lastName = user.lastName,
            roles = roles.toList(),
            authProvider = user.authProvider.name,
            organization =
                current?.let {
                    OrganizationSummary(
                        it.organization.id.toString(),
                        it.organization.name,
                        it.organization.status.name,
                        it.member.isManager,
                        it.organization.slug,
                    )
                },
            projects = current?.let(::projectsOf).orEmpty(),
            organizations =
                held.map {
                    MembershipSummary(
                        id = it.organization.id.toString(),
                        slug = it.organization.slug,
                        name = it.organization.name,
                        status = it.organization.status.name,
                        manager = it.member.isManager,
                        projects = projectsOf(it),
                        lastProjectId = lastProjectOf(it),
                    )
                },
            currentProjectId = TenantContext.get()?.projectId?.toString(),
            lastProjectId = user.lastProjectId?.toString(),
            emailVerified = user.emailVerifiedAt != null,
            onboarding = if (held.isEmpty()) onboardingOf(user, invitations.isNotEmpty(), mayCreate) else null,
            invitations = invitations,
            canCreateOrganization = mayCreate,
        )
    }

    /** The project [membership] remembers as its last, while the person still reaches it there; else null. */
    private fun lastProjectOf(membership: Membership): String? =
        membership.member.lastProjectId
            ?.takeIf { last -> membership.projects.any { it.project.id == last } }
            ?.toString()

    /** The projects [membership] reaches, with the person's roles in each, and whether each has QA. */
    private fun projectsOf(membership: Membership): List<ProjectSummary> =
        membership.projects.map {
            ProjectSummary(
                it.project.id.toString(),
                it.project.key,
                it.project.name,
                it.roles.sorted(),
                qa = membership.organization.qaEnabled && it.project.qaEnabled,
            )
        }

    /**
     * What [user], in no organization, waits for: their address confirmed first, then an open invitation to it ([invited]),
     * then what the sign-up mode offers. In mode OPEN they create an organization while [mayCreate] — they created fewer
     * than the limit ([OrganizationCreationRule]) — and else wait for an invitation, as in INVITE_ONLY.
     */
    private fun onboardingOf(
        user: User,
        invited: Boolean,
        mayCreate: Boolean,
    ): Onboarding {
        if (user.emailVerifiedAt == null) return Onboarding.VERIFY_EMAIL
        if (invited) return Onboarding.INVITED
        return when (signUpSettings.mode()) {
            SignupMode.OPEN -> if (mayCreate) Onboarding.CREATE_ORGANIZATION else Onboarding.WAIT_FOR_INVITATION
            SignupMode.INVITE_ONLY -> Onboarding.WAIT_FOR_INVITATION
            SignupMode.CLOSED -> Onboarding.SIGNUPS_CLOSED
        }
    }

    /** The same domains Google sign-in lets in ([AllowedEmailDomains]): a password sign-in's, and a refresh's. */
    private fun validateEmailDomain(email: String) {
        require(allowedEmailDomains.allows(email)) { allowedEmailDomains.refusal() }
    }
}
