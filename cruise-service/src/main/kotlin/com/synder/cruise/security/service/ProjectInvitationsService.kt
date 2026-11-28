package com.synder.cruise.security.service

import com.synder.cruise.security.dto.CreateInvitationRequest
import com.synder.cruise.security.dto.InvitationSent
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.dto.ProjectGrant
import com.synder.cruise.security.dto.ProjectInvitationItem
import com.synder.cruise.security.dto.ProjectInvitationRequest
import com.synder.cruise.security.dto.ProjectInvitationsResponse
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import java.util.UUID
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service

/**
 * A project's Invitations: invitations into the organization with access to the request's project alone, for its
 * PROJECT_MANAGER — or the organization MANAGER. The organization's invitations are [InvitationService]'s, and so is every
 * rule of a new one, a resend, a new link and a revoke: the same limits, address rules and answers as the Members page. A
 * project's page only narrows them — a new one is a MEMBER's with this project and no other, and it resends, renews and
 * revokes only an invitation of that kind; any other, of the organization's or another project's, is not found here (404).
 * Its list shows every invitation that gives the project, a manager's included, read-only but for its own kind.
 */
@Service
class ProjectInvitationsService(
    private val invitationService: InvitationService,
    private val rows: OrgInvitationRepository,
    private val invitationProjects: OrgInvitationProjectRepository,
) {
    /** The rows of the organization's Invitations tab that give the request's project, each with whether this page may act on it. */
    fun list(): ProjectInvitationsResponse {
        val projectId = requireProjectId()
        val tab = invitationService.list().invitations
        val given = tab.filter { item -> item.projects.any { it.projectId == projectId.toString() } }
        val own = ownKind(given.map { UUID.fromString(it.id) }, projectId)
        return ProjectInvitationsResponse(
            invitations = given.map { ProjectInvitationItem.of(it, editable = UUID.fromString(it.id) in own) },
            openCount = given.count { it.status == InvitationStatus.PENDING }.toLong(),
        )
    }

    /** A new invitation of [request]'s address: a MEMBER of the organization, with the request's project and its roles alone. */
    fun create(request: ProjectInvitationRequest): InvitationSent =
        invitationService.create(
            CreateInvitationRequest(
                email = request.email,
                orgRole = OrgRole.MEMBER,
                projects = listOf(ProjectGrant(requireProjectId(), request.roles)),
            ),
        )

    /** The invitation's email sent again, with a new link — when it is of this page's kind ([requireOwn]). */
    fun resend(id: UUID): InvitationSent {
        requireOwn(id)
        return invitationService.resend(id)
    }

    /** A new link for the invitation, with no email — when it is of this page's kind ([requireOwn]). */
    fun newLink(id: UUID): InvitationSent {
        requireOwn(id)
        return invitationService.newLink(id)
    }

    /** Revokes the invitation — when it is of this page's kind ([requireOwn]). */
    fun revoke(id: UUID) {
        requireOwn(id)
        invitationService.revoke(id)
    }

    /**
     * Refuses invitation [id] as not found unless it is of this page's kind: of the request's organization, a MEMBER's, and
     * giving the request's project and no other. An invitation's role and projects never change once it is made, so what is
     * checked here is what [InvitationService] then acts on.
     */
    private fun requireOwn(id: UUID) {
        val projectId = requireProjectId()
        if (id !in ownKind(listOf(id), projectId)) throw NotFoundException("Invitation not found")
    }

    /** Of invitations [ids], those of this page's kind: the request's organization's, MEMBER, and project [projectId] alone. */
    private fun ownKind(
        ids: List<UUID>,
        projectId: UUID,
    ): Set<UUID> {
        if (ids.isEmpty()) return emptySet()
        val orgId = TenantContext.get()?.orgId
        val members = rows.findAllById(ids).filter { it.orgId == orgId && !it.isManager }.mapNotNull(OrgInvitation::id)
        if (members.isEmpty()) return emptySet()
        val projects = invitationProjects.findWithRolesByInvitationIdIn(members).groupBy({ it.invitationId }, { it.projectId })
        return members.filterTo(mutableSetOf()) { projects[it].orEmpty().toSet() == setOf(projectId) }
    }

    private fun requireProjectId(): UUID {
        val tenant = TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("Open a project to manage its invitations")
        return tenant.projectId ?: throw IllegalArgumentException("Open a project to manage its invitations")
    }
}
