package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProjectAccessChange
import com.synder.cruise.security.dto.ProjectPeopleProject
import com.synder.cruise.security.dto.ProjectPeopleResponse
import com.synder.cruise.security.dto.ProjectPersonChange
import com.synder.cruise.security.dto.ProjectPersonResponse
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

private const val PEOPLE_REFUSED = "Only the project's Leads and Project Managers, and the organization's managers, change its people"

/**
 * A project's People page: who in the organization reaches the request's project, with which roles, and their change of
 * it. It acts on the request's project only: the tenant names it, never the client. The organization's Members page is
 * [MemberService]'s; people join the organization through invitations ([ProjectInvitationsService] for this project).
 *
 * An organization MANAGER and the project's PROJECT_MANAGER give and take away access and any project role; a LEAD switches
 * only DEVELOPER, QA and PRODUCT_OWNER ([Roles.LEAD_ASSIGNABLE]) of people who have access. On their own row anyone switches
 * those alone. An organization manager's row is not this page's: they reach every project, and are changed on Members.
 *
 * A change locks the organization's row, as the Members page's does, and is written as that page writes it
 * ([ProjectAccessWrites]); one that takes a project or a role away announces it ([MemberAccessLost]), so the person's live
 * sessions close once it commits.
 */
@Service
class ProjectPeopleService(
    private val users: UserRepository,
    private val organizations: OrganizationRepository,
    private val members: OrgMemberRepository,
    private val projects: ProjectRepository,
    private val projectMembers: ProjectMemberRepository,
    private val accessWrites: ProjectAccessWrites,
    private val events: ApplicationEventPublisher,
    private val userTokenService: UserTokenService,
) {
    /**
     * Every enabled member of the organization, by name, with their access to the project: the same few statements however
     * many people — the memberships, their accounts, their access to the project with its roles, and the project tokens.
     */
    @Transactional(readOnly = true)
    fun list(): ProjectPeopleResponse {
        val (tenant, project) = requireProject()
        val organization = organizationOf(tenant)
        val memberships = members.findByOrgId(tenant.orgId)
        val accounts = if (memberships.isEmpty()) emptyMap() else users.findWithRolesByIdIn(memberships.map { it.userId }).associateBy { it.id!! }
        val access =
            if (memberships.isEmpty()) {
                emptyMap()
            } else {
                projectMembers.findWithRolesByMemberIdIn(memberships.map { it.id!! }, listOf(project.id!!)).associateBy { it.memberId }
            }
        val withToken = userTokenService.withGithubTokenFor(accounts.values.filter { it.enabled }, project.id!!)
        val people =
            memberships.mapNotNull { member ->
                accounts[member.userId]?.takeIf { it.enabled }?.let { personOf(it, member, access[member.id!!], it.id in withToken) }
            }
        return ProjectPeopleResponse(projectOf(project, organization), people.sortedBy { it.name.lowercase() })
    }

    /**
     * Gives [userId] the project with exactly the roles [change] names, or takes it away. Refused before anything is
     * written: someone not in the organization (404 `NOT_FOUND`), an organization manager's row (409 `ORG_MANAGER`), one's
     * own access, LEAD or PROJECT_MANAGER (409 `SELF`), a Lead's change of access (403 `LEAD_ACCESS`) or of LEAD or
     * PROJECT_MANAGER (403 `LEAD_ROLES`), a role that is no project role, or QA where the project has none (400).
     */
    @Transactional
    fun update(
        userId: UUID,
        change: ProjectPersonChange,
    ): ProjectPersonResponse {
        val (tenant, project) = requireProject()
        val managesProject = Caller.isManager() || Caller.hasRole(Roles.PROJECT_MANAGER)
        if (!managesProject && !Caller.hasRole(Roles.LEAD)) throw AccessDeniedException(PEOPLE_REFUSED)
        // As the Members page locks it: two changes of one person's access take turns.
        val organization = organizations.findByIdForUpdate(tenant.orgId) ?: throw NotFoundException("Organization not found: ${tenant.orgId}")
        val user = users.findById(userId).orElse(null)
        val member = user?.let { members.findByOrgIdAndUserId(tenant.orgId, it.id!!) } ?: throw MembershipRefusal.notFound(userId)
        val self = Caller.isSelf(user.email)
        if (member.isManager) throw if (self) MembershipRefusal.projectSelf() else MembershipRefusal.orgManager(nameOf(user))
        if (self || !managesProject) requireDeveloperAndQaOnly(member, project, change, self)
        val roles = if (change.access) change.roles else emptyList()
        ProjectGrants.requireValid(listOf(project.id!! to roles), listOf(project))
        require(Roles.QA !in roles || qaOf(project, organization)) { "${project.name} has no QA: the QA role can't be given in it" }

        val written = accessWrites.apply(member, listOf(ProjectAccessChange(project.id!!, change.access, roles)), listOf(project), ::callerId)
        if (written.taken) events.publishEvent(MemberAccessLost(user.email))
        val note = written.notes.joinToString("; ").ifEmpty { "${project.name}: no change" }
        AuditNote.set("${nameOf(user)}: $note")
        logger.info { "Changed ${user.email}'s access to project ${project.key} of organization ${tenant.orgId}: $note" }
        val held = accessWrites.accessOf(member, listOf(project)).firstOrNull()
        return personOf(user, member, held, userTokenService.withGithubTokenFor(listOf(user), project.id!!).isNotEmpty())
    }

    /**
     * Refuses [change] unless it keeps [member]'s access to [project] and their LEAD and PROJECT_MANAGER as they are: on
     * one's own row ([self]), and on any row of a Lead's.
     */
    private fun requireDeveloperAndQaOnly(
        member: OrgMember,
        project: Project,
        change: ProjectPersonChange,
        self: Boolean,
    ) {
        val held = accessWrites.accessOf(member, listOf(project)).firstOrNull()
        if (held == null || !change.access) throw if (self) MembershipRefusal.projectSelf() else MembershipRefusal.leadAccess(project.name)
        val managersOnly = Roles.PROJECT_ROLES - Roles.LEAD_ASSIGNABLE
        val kept = held.roles.map { it.name }.filterTo(mutableSetOf()) { it in managersOnly }
        if (change.roles.filterTo(mutableSetOf()) { it in managersOnly } != kept) {
            throw if (self) MembershipRefusal.projectSelfRoles() else MembershipRefusal.leadRoles()
        }
    }

    private fun personOf(
        user: User,
        member: OrgMember,
        access: ProjectMember?,
        hasGithubToken: Boolean,
    ) = ProjectPersonResponse(
        userId = user.id.toString(),
        name = nameOf(user),
        email = user.email,
        orgManager = member.isManager,
        access = member.isManager || access != null,
        roles =
            access
                ?.roles
                ?.map { it.name }
                ?.filter { it in Roles.PROJECT_ROLES }
                ?.sorted()
                .orEmpty(),
        hasGithubToken = hasGithubToken,
    )

    /** The request's tenant and its project — live, and of the tenant's organization; refused without one. */
    private fun requireProject(): Pair<Tenant, Project> {
        val tenant =
            TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("Open a project to manage its people")
        val projectId = tenant.projectId ?: throw IllegalArgumentException("Open a project to manage its people")
        val project =
            projects.findById(projectId).orElse(null)?.takeIf { it.orgId == tenant.orgId && it.archivedAt == null }
                ?: throw NotFoundException("Project not found: $projectId")
        return tenant to project
    }

    private fun organizationOf(tenant: Tenant): Organization =
        organizations.findById(tenant.orgId).orElseThrow { NotFoundException("Organization not found: ${tenant.orgId}") }

    private fun projectOf(
        project: Project,
        organization: Organization,
    ) = ProjectPeopleProject(project.id.toString(), project.key, project.name, qa = qaOf(project, organization))

    private fun qaOf(
        project: Project,
        organization: Organization,
    ): Boolean = organization.qaEnabled && project.qaEnabled

    private fun callerId(): UUID? = Caller.email()?.let(users::findByEmail)?.id

    private fun nameOf(user: User): String = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifEmpty { user.email }
}
