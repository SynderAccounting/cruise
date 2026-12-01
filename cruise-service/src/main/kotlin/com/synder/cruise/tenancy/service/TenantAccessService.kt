package com.synder.cruise.tenancy.service

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Who reaches which project with which roles; the request filter, the WebSocket and `/api/auth/me` all ask here. A person may
 * belong to several organizations: in each, a MANAGER reaches every live project, anyone else the projects given to them
 * (`project_members`). A request runs in one organization and project ([decide]) and holds that one membership's roles only:
 * MANAGER of one organization is never a right in another.
 *
 * Four queries per request however many memberships (a fifth for the last opened project only when choosing among several).
 * None of these tables is tenant-filtered, so no tenant needs to be set to read them.
 */
@Service
class TenantAccessService(
    private val members: OrgMemberRepository,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val projectMembers: ProjectMemberRepository,
    private val users: UserRepository,
) : ProjectReach,
    ProjectRoles {
    /**
     * One statement ([OrgMemberRepository.reachesProject]) granting what [decide] would, with two deliberate differences: [email]
     * is trimmed and matched in any case, since it may come from an operator, Jira, an agent owner or Slack; and a disabled
     * account reaches nothing. [decide] takes the principal's name exactly as `users.email` stores it and refuses any other spelling.
     */
    override fun reaches(
        email: String,
        projectId: UUID,
    ): Boolean = members.reachesProject(email.trim(), projectId)

    /**
     * Every organization [email] belongs to (oldest membership first) with the projects and project roles reached in each; a
     * membership whose organization row is gone is skipped. Ignores organization status, so it describes and never authorizes:
     * that is [decide]'s. [email] is the principal's name exactly as `users.email` stores it, never a typed, Slack or Jira
     * address, which may differ in case or belong to someone else.
     */
    @Transactional(readOnly = true)
    fun membershipsOf(email: String): List<Membership> {
        val held = members.findAllByUserEmail(email)
        if (held.isEmpty()) return emptyList()
        val orgIds = held.map { it.orgId }.distinct()
        val byId = organizations.findAllById(orgIds).associateBy { it.id!! }
        val live = projects.findByOrgIdInAndArchivedAtIsNullOrderByCreatedAtAsc(orgIds)
        val given =
            if (live.isEmpty()) {
                emptyMap()
            } else {
                // Project roles only, by allow-list: an ADMIN or MANAGER row would otherwise become the request's authority, and a role
                // added to `roles` without a scope defaults to PROJECT. Keyed by membership, so access given through one membership to
                // another organization's project counts nowhere.
                projectMembers
                    .findWithRolesByMemberIdIn(held.map { it.id!! }, live.map { it.id!! })
                    .associate { access ->
                        (access.memberId to access.projectId) to access.roles.map { it.name }.filterTo(mutableSetOf()) { it in Roles.PROJECT_ROLES }
                    }
            }
        val liveByOrg = live.groupBy { it.orgId }
        return held.mapNotNull { member ->
            val organization = byId[member.orgId] ?: return@mapNotNull null
            val reachable =
                liveByOrg[member.orgId]
                    .orEmpty()
                    .filter { member.isManager || (member.id to it.id) in given }
                    .map { ProjectAccess(it, given[member.id to it.id].orEmpty()) }
            Membership(organization, member, reachable)
        }
    }

    /** [email]'s membership of [orgId] as [membershipsOf] describes it; null when not a member. */
    @Transactional(readOnly = true)
    fun membershipIn(
        email: String,
        orgId: UUID,
    ): Membership? = membershipsOf(email).firstOrNull { it.organization.id == orgId }

    /** [projectId] as [email] reaches it, with the membership (its own organization's) it is reached through; null when not reached. */
    @Transactional(readOnly = true)
    fun standingIn(
        email: String,
        projectId: UUID,
    ): ProjectStanding? =
        membershipsOf(email).firstNotNullOfOrNull { membership ->
            membership.projects.firstOrNull { it.project.id == projectId }?.let { ProjectStanding(membership, it) }
        }

    /** [email]'s roles in [projectId] as their own request would carry them ([ProjectStanding.roles]); empty when not reached. */
    @Transactional(readOnly = true)
    override fun rolesIn(
        email: String,
        projectId: UUID,
    ): Set<String> = standingIn(email, projectId)?.roles.orEmpty()

    /** [decide] with no organization named. */
    @Transactional(readOnly = true)
    fun decide(
        email: String,
        requestedProject: String?,
    ): AccessDecision = decideIn(email, requestedProject, requestedOrg = null)

    /**
     * What a request of [email] runs as when it names [requestedProject] (id or key) and [requestedOrg] (id or slug, any case),
     * either null for none. A person in no organization runs as nobody, and any project or organization they name is refused.
     *
     * A named project is looked for among the person's organizations, narrowed to [requestedOrg] when named: an organization not
     * theirs is `NO_ORGANIZATION_ACCESS`, a project not reached `NO_PROJECT_ACCESS`, and a key matching projects in several
     * organizations `AMBIGUOUS_PROJECT` (an id never does). Naming no project, it runs where [fallback] picks among the ACTIVE
     * organizations. An organization that is not ACTIVE is refused with its status: the first one when none is, or the named
     * project's. Roles are those of the one membership it runs in.
     */
    @Transactional(readOnly = true)
    fun decide(
        email: String,
        requestedProject: String?,
        requestedOrg: String?,
    ): AccessDecision = decideIn(email, requestedProject, requestedOrg)

    private fun decideIn(
        email: String,
        requestedProject: String?,
        requestedOrg: String?,
    ): AccessDecision {
        val held = membershipsOf(email)
        if (held.isEmpty()) {
            return if (requestedProject == null && requestedOrg == null) {
                AccessDecision.Granted(TenantGrant.NOBODY)
            } else {
                AccessDecision.Refused(TenantRefusal.NOT_IN_ANY_ORGANIZATION)
            }
        }
        val scope =
            if (requestedOrg == null) {
                held
            } else {
                listOf(namedOrganization(held, requestedOrg) ?: return refused(TenantRefusal.NO_ORGANIZATION_ACCESS, NO_ORGANIZATION))
            }
        val active = scope.filter { it.organization.status == OrganizationStatus.ACTIVE }
        if (active.isEmpty()) return notActive(scope.first().organization)
        val chosen =
            if (requestedProject != null) {
                when (val named = named(scope, requestedProject)) {
                    is Named.Found -> named.place
                    Named.None -> return refused(TenantRefusal.NO_PROJECT_ACCESS, "You have no access to this project")
                    Named.Several ->
                        return refused(
                            TenantRefusal.AMBIGUOUS_PROJECT,
                            "Several of your organizations have a project $requestedProject — name the organization",
                        )
                }
            } else {
                fallback(email, active, organizationNamed = requestedOrg != null)
            }
        val organization = chosen.membership.organization
        if (organization.status != OrganizationStatus.ACTIVE) return notActive(organization)
        val roles = (if (chosen.membership.member.isManager) setOf(Roles.MANAGER) else emptySet()) + chosen.project?.roles.orEmpty()
        val tenant =
            Tenant(
                organization.id!!,
                chosen.project?.project?.id,
                chosen.project
                    ?.project
                    ?.storageKey
                    .orEmpty(),
            )
        return AccessDecision.Granted(TenantGrant(tenant, roles, member = true))
    }

    /**
     * By id, else by slug, any case, among the person's own organizations only, so another organization is refused exactly as a
     * missing one.
     */
    private fun namedOrganization(
        held: List<Membership>,
        name: String,
    ): Membership? =
        held.firstOrNull { name.equals(it.organization.id.toString(), ignoreCase = true) }
            ?: held.firstOrNull { name.equals(it.organization.slug, ignoreCase = true) }

    /**
     * The project a request naming none runs in (the CLI, a page's first `/me`, organization pages): the only one reached; of
     * several, the last opened while still reached, else the oldest (oldest membership first); reaching none, no project in the
     * first organization. With [organizationNamed], that membership's own last project (`org_members.last_project_id`) comes
     * first; naming none, it counts for nothing. The last project is read only when there are several to choose from.
     */
    private fun fallback(
        email: String,
        active: List<Membership>,
        organizationNamed: Boolean,
    ): Place {
        val reach = active.flatMap { membership -> membership.projects.map { Place(membership, it) } }
        if (reach.isEmpty()) return Place(active.first(), project = null)
        if (reach.size == 1) return reach.single()
        val ownLast = if (organizationNamed) active.single().member.lastProjectId else null
        ownLast?.let { id -> reach.firstOrNull { it.project?.project?.id == id } }?.let { return it }
        val last = users.findLastProjectIdByEmail(email)
        return reach.firstOrNull { it.project?.project?.id == last } ?: reach.first()
    }

    /**
     * By id, else by key, any case, among the person's own projects only, so another organization's project is refused exactly as
     * a missing one. A key is unique only within an organization, so it may match one in each of two.
     */
    private fun named(
        scope: List<Membership>,
        name: String,
    ): Named {
        val reachable = scope.flatMap { membership -> membership.projects.map { ProjectStanding(membership, it) } }
        val matches =
            reachable
                .filter {
                    name.equals(
                        it.access.project.id
                            .toString(),
                        ignoreCase = true,
                    )
                }.ifEmpty { reachable.filter { name.equals(it.access.project.key, ignoreCase = true) } }
        return when (matches.size) {
            0 -> Named.None
            1 -> Named.Found(matches.single().let { Place(it.membership, it.access) })
            else -> Named.Several
        }
    }

    private fun notActive(organization: Organization) =
        refused(TenantRefusal.ORG_NOT_ACTIVE, "${organization.name} is ${organization.status.name.lowercase()}")

    private fun refused(
        code: String,
        message: String,
    ) = AccessDecision.Refused(TenantRefusal(code, message))

    private data class Place(
        val membership: Membership,
        val project: ProjectAccess?,
    )

    private sealed interface Named {
        data class Found(
            val place: Place,
        ) : Named

        data object None : Named

        data object Several : Named
    }

    private companion object {
        /** Names no organization: the one asked for may be another's, or none at all. */
        const val NO_ORGANIZATION = "You are not a member of this organization"
    }
}
