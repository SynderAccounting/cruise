package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.MemberProjectAccess
import com.synder.cruise.security.dto.MemberResponse
import com.synder.cruise.security.dto.MembersResponse
import com.synder.cruise.security.dto.OrgProjectResponse
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.dto.UpdateMemberRequest
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * The Members page: a MANAGER's view of their organization's people, whether they manage it, and their access and roles in
 * each live project. It acts on the caller's organization only, as the request's tenant names it, never the client. People
 * join through invitations and leave through [MembershipRemovalService]; deleting an account is the admin panel's.
 *
 * A change is checked whole before any of it is written, so a refused one writes nothing; project access is written as a
 * project's People page writes it ([ProjectAccessWrites]). A change that could leave the organization without an enabled
 * MANAGER locks its row first, so two managers demoting each other take turns and the second is refused. A change that may
 * cut someone off announces it ([MemberAccessLost]), and their WebSocket sessions are closed once it commits.
 */
@Service
class MemberService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val organizations: OrganizationRepository,
    private val members: OrgMemberRepository,
    private val projects: ProjectRepository,
    private val projectMembers: ProjectMemberRepository,
    private val events: ApplicationEventPublisher,
    private val userIdentitiesService: UserIdentitiesService,
    private val accessWrites: ProjectAccessWrites,
    private val userTokenService: UserTokenService,
) {
    /** The live projects and the people with their access, in the same few statements however many people. */
    @Transactional(readOnly = true)
    fun list(): MembersResponse {
        val tenant = requireTenant()
        val live = liveProjects(tenant)
        val memberships = members.findByOrgId(tenant.orgId)
        if (memberships.isEmpty()) return MembersResponse(live.map(::projectOf), emptyList())
        val accounts = users.findWithRolesByIdIn(memberships.map { it.userId }).associateBy { it.id!! }
        val access =
            if (live.isEmpty()) {
                emptyMap()
            } else {
                projectMembers.findWithRolesByMemberIdIn(memberships.map { it.id!! }, live.map { it.id!! }).groupBy { it.memberId }
            }
        val linked = userIdentitiesService.providersOf(memberships.map { it.userId })
        val projectTokens = userTokenService.projectTokensOf(accounts.keys, live.map { it.id!! })
        val people =
            memberships.mapNotNull { member ->
                accounts[member.userId]?.let {
                    toResponse(it, member, access[member.id!!].orEmpty(), live, linked[member.userId].orEmpty(), projectTokens[it.id].orEmpty())
                }
            }
        return MembersResponse(live.map(::projectOf), people.sortedBy(::sortKey))
    }

    /**
     * Changes [userId] as [request] asks; a field left out, or a project not listed, stays as it is. A non-member of the
     * caller's organization is not found (404) before any row is locked. All or nothing: every check runs before the first
     * write, after locking the organization's row and then the account's (the account's row is what an invitation's accept and
     * a new organization take first, [UserRepository.lockById]), so the counts see every change committed meanwhile. Disabling
     * a platform ADMIN (a platform admin's act) first takes the ADMIN role's row, in [AdminPeopleService]'s order (role, organizations,
     * account), and the last enabled one is never disabled (`LAST_ADMIN`).
     *
     * The account is the person's in every organization. While it belongs to another too, only a platform admin disables or
     * enables it (409 `SHARED_ACCOUNT`): a manager would lock them out of the others, or back into them. That disable locks
     * every organization of theirs in id order and is refused while they are the only enabled manager of another one with
     * other members. Renaming is refused too then; only the owner renames, in their profile. No refusal names another
     * organization.
     */
    @Transactional
    fun update(
        userId: UUID,
        request: UpdateMemberRequest,
    ): MemberResponse {
        val tenant = requireTenant()
        // Before any lock: someone not in the caller's organization is not found, and no row of theirs is locked for it.
        if (!members.existsByOrgIdAndUserId(tenant.orgId, userId)) throw NotFoundException("User not found: $userId")
        if (request.enabled == false && users.findPerson(userId)?.platformAdmin == true) roles.lockByName(Roles.ADMIN)
        val locked = lockOrganizations(tenant, userId, everyOneOfTheirs = request.enabled == false)
        users.lockById(userId) ?: throw NotFoundException("User not found: $userId")
        val (user, member) = memberOrThrow(userId, tenant)
        val live = liveProjects(tenant)
        val changes = request.projects.orEmpty()
        ProjectGrants.requireValid(changes.map { it.projectId to (if (it.access) it.roles else emptyList()) }, live)
        val disabling = request.enabled == false && user.enabled
        val enabling = request.enabled == true && !user.enabled
        val demoting = request.orgRole == OrgRole.MEMBER && member.isManager
        val name = nameFrom(user, request)
        if (disabling) {
            requireNotSelf(user, "disable")
        }
        if (disabling || enabling) {
            requirePlatformAdminFor(if (disabling) "disable" else "enable", user)
        }
        // The platform's decision stands: an account a platform admin disabled is enabled again by a platform admin alone.
        if (enabling && !Caller.isAdmin() && user.disabledByPlatform) throw MembershipRefusal.platformDisabled(nameOf(user))
        if ((disabling || enabling) && !Caller.isAdmin() && members.existsByUserIdAndOrgIdNot(user.id!!, tenant.orgId)) {
            throw if (disabling) MembershipRefusal.sharedAccountDisable(nameOf(user)) else MembershipRefusal.sharedAccountEnable(nameOf(user))
        }
        if (disabling) requireAnotherEnabledAdmin(user)
        if (disabling || demoting) requireAnotherEnabledManager(tenant, user, member)
        if (disabling) requireAnotherEnabledManagerElsewhere(tenant, user, locked)
        if (name != null && members.existsByUserIdAndOrgIdNot(user.id!!, tenant.orgId)) throw MembershipRefusal.sharedAccount(nameOf(user))

        val who = nameOf(user)
        val account = listOfNotNull(name?.let { rename(user, it) }, setEnabled(user, request.enabled))
        val role = setOrgRole(member, request.orgRole)
        if (account.isNotEmpty()) users.save(user)
        if (role != null) members.save(member)
        val done = account + listOfNotNull(role) + accessWrites.apply(member, changes, live, ::callerId).notes
        if (disabling || demoting || changes.any { !it.access }) events.publishEvent(MemberAccessLost(user.email))
        val note = done.joinToString("; ").ifEmpty { "no change" }
        AuditNote.set("$who: $note")
        logger.info { "Updated member ${user.email} of organization ${tenant.orgId}: $note" }
        val projectTokens = userTokenService.projectTokensOf(listOf(user.id!!), live.map { it.id!! })[user.id].orEmpty()
        return toResponse(user, member, accessOf(member, live), live, userIdentitiesService.of(user.id!!).map { it.provider }.toSet(), projectTokens)
    }

    /** The name [request] gives [user] as (first, last), a blank part clearing it; null when it changes nothing. */
    private fun nameFrom(
        user: User,
        request: UpdateMemberRequest,
    ): Pair<String?, String?>? {
        val first = if (request.firstName != null) request.firstName.trim().ifBlank { null } else user.firstName
        val last = if (request.lastName != null) request.lastName.trim().ifBlank { null } else user.lastName
        return if (first == user.firstName && last == user.lastName) null else first to last
    }

    private fun rename(
        user: User,
        name: Pair<String?, String?>,
    ): String {
        val (first, last) = name
        user.firstName = first
        user.lastName = last
        return "renamed to ${listOfNotNull(first, last).joinToString(" ").ifEmpty { "no name" }}"
    }

    /**
     * In a statement of its own: a disable also changes the credentials, so old tokens stay ended after a re-enable
     * ([UserRepository.disable]). Answers the audit note, or null.
     */
    private fun setEnabled(
        user: User,
        enabled: Boolean?,
    ): String? {
        if (enabled == null || enabled == user.enabled) return null
        if (enabled) users.enable(user.id!!, Instant.now()) else users.disable(user.id!!, Instant.now(), byPlatform = false)
        user.enabled = enabled
        return if (enabled) "account enabled" else "account disabled"
    }

    private fun setOrgRole(
        member: OrgMember,
        wanted: OrgRole?,
    ): String? {
        if (wanted == null || (wanted == OrgRole.MANAGER) == member.isManager) return null
        member.role = if (wanted == OrgRole.MANAGER) role(Roles.MANAGER) else null
        return if (wanted == OrgRole.MANAGER) "Member → Manager" else "Manager → Member"
    }

    private fun requireNotSelf(
        user: User,
        action: String,
    ) {
        check(!Caller.isSelf(user.email)) { "You cannot $action your own account" }
    }

    /** A platform ADMIN's account is the platform's: a MANAGER who is not a platform ADMIN may not [action] it. */
    private fun requirePlatformAdminFor(
        action: String,
        user: User,
    ) {
        if (user.roles.any { it.name == Roles.ADMIN } && !Caller.isAdmin()) {
            throw AccessDeniedException("Only a platform admin may $action a platform admin's account")
        }
    }

    /** The platform keeps an enabled platform ADMIN: [user], one of them, is disabled only while another is left. */
    private fun requireAnotherEnabledAdmin(user: User) {
        if (user.roles.none { it.name == Roles.ADMIN } || !user.enabled) return
        if (users.countEnabledByRoleName(Roles.ADMIN) <= 1) {
            throw AdminRefusal.conflict(AdminRefusal.LAST_ADMIN, "The last platform admin can't be disabled.")
        }
    }

    /**
     * The organization keeps an enabled MANAGER: [user] stops being one (demoted, disabled or deleted) only while another is
     * left. A disabled manager does not count.
     */
    private fun requireAnotherEnabledManager(
        tenant: Tenant,
        user: User,
        member: OrgMember,
    ) {
        if (!member.isManager || !user.enabled) return
        check(members.countEnabledByOrgIdAndRoleName(tenant.orgId, Roles.MANAGER) > 1) {
            "${user.email} is the organization's only enabled manager — make someone else a manager first"
        }
    }

    /**
     * Every other organization of [user]'s with other members keeps an enabled MANAGER when the account is disabled
     * ([PersonGuards]), counted in the organizations [locked] holds. The refusal names no organization: the caller may manage
     * [tenant]'s alone.
     */
    private fun requireAnotherEnabledManagerElsewhere(
        tenant: Tenant,
        user: User,
        locked: Set<UUID>,
    ) {
        if (!user.enabled) return
        val elsewhere = members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).filter { it.orgId != tenant.orgId }
        check(elsewhere.all { it.orgId in locked }) { "${user.email}'s organizations changed meanwhile: try again" }
        val lastManager =
            elsewhere.any {
                it.isManager && members.countEnabledByOrgIdAndRoleName(it.orgId, Roles.MANAGER) <= 1 && members.countByOrgId(it.orgId) > 1
            }
        check(!lastManager) {
            "${user.email} is the only enabled manager of another organization of theirs — someone else has to manage it first"
        }
    }

    /**
     * Locks [tenant]'s organization's row and, with [everyOneOfTheirs], every organization of [userId]'s, in id order as text
     * (the order [AdminPeopleService] takes too). Answers the organizations locked.
     */
    private fun lockOrganizations(
        tenant: Tenant,
        userId: UUID,
        everyOneOfTheirs: Boolean,
    ): Set<UUID> {
        val theirs = if (everyOneOfTheirs) members.findAllByUserIdOrderByCreatedAtAscIdAsc(userId).map { it.orgId } else emptyList()
        val ids = (theirs + tenant.orgId).distinct().sortedBy { it.toString() }
        ids.forEach { orgId ->
            val found = organizations.findByIdForUpdate(orgId)
            if (orgId == tenant.orgId && found == null) throw NotFoundException("Organization not found: ${tenant.orgId}")
        }
        return ids.toSet()
    }

    private fun memberOrThrow(
        id: UUID,
        tenant: Tenant,
    ): Pair<User, OrgMember> {
        val user = users.findById(id).orElse(null)
        val member = user?.let { members.findByOrgIdAndUserId(tenant.orgId, it.id!!) }
        if (user == null || member == null) throw NotFoundException("User not found: $id")
        return user to member
    }

    private fun requireTenant(): Tenant =
        TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("Open an organization to manage its members")

    private fun liveProjects(tenant: Tenant): List<Project> = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(tenant.orgId)

    private fun accessOf(
        member: OrgMember,
        live: List<Project>,
    ): List<ProjectMember> = accessWrites.accessOf(member, live)

    private fun callerId(): UUID? = Caller.email()?.let(users::findByEmail)?.id

    private fun role(name: String): Role = roles.findByName(name) ?: error("Role '$name' is not defined in this portal")

    private fun nameOf(user: User): String = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifEmpty { user.email }

    private fun sortKey(member: MemberResponse): String =
        listOfNotNull(member.firstName, member.lastName).joinToString(" ").ifEmpty { member.email }.lowercase()

    private fun projectOf(project: Project) =
        OrgProjectResponse(id = project.id.toString(), key = project.key, name = project.name, qa = project.qaEnabled)

    /** Only project roles, by the allow-list the requests' rights go through ([com.synder.cruise.tenancy.service.TenantAccessService]). */
    private fun accessView(
        row: ProjectMember,
        hasGithubToken: Boolean,
    ) = MemberProjectAccess(
        row.projectId.toString(),
        row.roles
            .map { it.name }
            .filter { it in Roles.PROJECT_ROLES }
            .sorted(),
        hasGithubToken,
    )

    /** PASSWORD when the account has one, then GOOGLE once signed in with it, then GITHUB and ATLASSIAN while linked. */
    private fun signInMethods(
        user: User,
        linked: Set<SignInProvider>,
    ): List<String> =
        listOfNotNull("PASSWORD".takeIf { user.password != null }) +
            SignInProvider.entries
                .filter { it in linked || (it == SignInProvider.GOOGLE && user.authProvider == AuthProvider.GOOGLE) }
                .map { it.name }

    /** Whether the caller may disable or remove them is decided here, so the answer never says who is a platform admin. */
    private fun toResponse(
        user: User,
        member: OrgMember,
        access: List<ProjectMember>,
        live: List<Project>,
        linked: Set<SignInProvider>,
        projectTokens: Set<UUID>,
    ): MemberResponse {
        val order = live.mapIndexed { index, project -> project.id!! to index }.toMap()
        val untouchable = Caller.isSelf(user.email) || (user.roles.any { it.name == Roles.ADMIN } && !Caller.isAdmin())
        return MemberResponse(
            userId = user.id.toString(),
            email = user.email,
            firstName = user.firstName,
            lastName = user.lastName,
            authProvider = user.authProvider.name,
            signInMethods = signInMethods(user, linked),
            enabled = user.enabled,
            disabledByPlatform = !user.enabled && user.disabledByPlatform,
            orgRole = if (member.isManager) OrgRole.MANAGER else OrgRole.MEMBER,
            joinedAt = member.createdAt,
            projects =
                access
                    .filter { it.projectId in order }
                    .sortedBy { order.getValue(it.projectId) }
                    .map { accessView(it, it.projectId in projectTokens) },
            githubTokenProjectIds = live.mapNotNull { project -> project.id?.takeIf { it in projectTokens }?.toString() },
            canDisable = !untouchable,
            canRemove = !untouchable,
        )
    }
}
