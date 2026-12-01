package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProfileResponse
import com.synder.cruise.security.dto.RoleProjectResponse
import com.synder.cruise.security.dto.UpdateProfileRequest
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * What a person may change about their OWN account: their name. Their GitHub tokens, one per project, live next door in
 * [UserTokenService].
 *
 * The profile reports the roles their requests hold in the project open now ([rolesNow]); nobody picks a role for
 * themselves — a project's roles are given on its People page ([ProjectPeopleService]). Someone in no organization holds
 * none: their requests run as nobody, with the account's platform roles alone.
 */
@Service
class UserProfileService(
    private val userRepository: UserRepository,
    private val members: OrgMemberRepository,
    private val projectMembers: ProjectMemberRepository,
    private val userTokenService: UserTokenService,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
) {
    @Transactional(readOnly = true)
    fun getProfile(email: String): ProfileResponse = findOrThrow(email).toProfile()

    @Transactional
    fun updateProfile(
        email: String,
        request: UpdateProfileRequest,
    ): ProfileResponse {
        Caller.refuseDemo()
        val user = findOrThrow(email)
        val nameBefore = fullName(user)
        if (request.firstName != null) user.firstName = request.firstName.trim().ifBlank { null }
        if (request.lastName != null) user.lastName = request.lastName.trim().ifBlank { null }
        val changes = mutableListOf<String>()
        fullName(user).takeIf { it != nameBefore }?.let { changes += "name ${nameBefore ?: "(none)"} → ${it ?: "(none)"}" }

        userRepository.save(user)
        // What the audit row says: the change itself, never a dump of the whole profile answered.
        AuditNote.set(if (changes.isEmpty()) "Own profile saved, nothing changed" else "Own profile: ${changes.joinToString("; ")}")
        val profile = user.toProfile()
        logger.info { "Profile updated for $email (roles: ${profile.roles})" }
        return profile
    }

    private fun fullName(user: User): String? = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifBlank { null }

    /**
     * The roles the person's requests hold now: their platform roles, and a member's MANAGER and roles in the open project —
     * kept by the same allow-lists as the requests' rights ([com.synder.cruise.tenancy.service.TenantAccessService],
     * [com.synder.cruise.tenancy.TenantAuthorities]), so the profile and `/api/auth/me` agree: platform roles alone
     * for someone in no organization.
     */
    private fun rolesNow(user: User): Set<String> {
        val platform = user.roles.map { it.name }.filter { it in Roles.PLATFORM_ROLES }
        val held = user.id?.let(members::findAllByUserIdOrderByCreatedAtAscIdAsc).orEmpty()
        // The membership of the organization the request runs in; a request run as nobody — every organization of theirs
        // not active — is told of their oldest.
        val tenantOrg = TenantContext.get()?.orgId
        val member = (if (tenantOrg != null) held.firstOrNull { it.orgId == tenantOrg } else held.firstOrNull()) ?: return platform.toSet()
        val inProject =
            TenantContext
                .get()
                ?.projectId
                ?.let { projectMembers.findByProjectIdAndMemberId(it, member.id!!) }
                ?.roles
                ?.map { it.name }
                ?.filter { it in Roles.PROJECT_ROLES }
                .orEmpty()
        return (platform + listOfNotNull(Roles.MANAGER.takeIf { member.isManager }) + inProject).toSet()
    }

    private fun findOrThrow(email: String): User =
        userRepository.findByEmail(email)
            ?: throw NotFoundException("User not found: $email")

    private fun User.toProfile() =
        ProfileResponse(
            email = email,
            firstName = firstName,
            lastName = lastName,
            roles = rolesNow(this),
            authProvider = authProvider.name,
            roleProject = roleProject(this),
        )

    /**
     * The project the request runs in — whose roles the profile reports — with whether [user] saved a GitHub token for it;
     * null outside an organization, or when the request runs in none of its projects.
     */
    private fun roleProject(user: User): RoleProjectResponse? {
        val tenant = TenantContext.get()?.takeUnless { it.isPlatform } ?: return null
        val project = tenant.projectId?.let { projects.findById(it).orElse(null) }?.takeIf { it.orgId == tenant.orgId } ?: return null
        val organization = organizations.findById(project.orgId).orElse(null) ?: return null
        return RoleProjectResponse(
            id = project.id.toString(),
            key = project.key,
            name = project.name,
            organizationId = organization.id.toString(),
            organizationName = organization.name,
            hasGithubToken = userTokenService.hasGithubTokenFor(user.email, project.id),
        )
    }
}
