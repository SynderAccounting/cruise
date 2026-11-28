package com.synder.cruise.security.service

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.dto.InvitationProjectSummary
import com.synder.cruise.security.dto.InvitationSummary
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * An address's open invitations — PENDING and not expired, of an ACTIVE organization: what lets a new account be made for the address while
 * sign-up is CLOSED — the form's with the invitation's own token, Google's for the address it proved — and what
 * `/api/auth/me` lists for a confirmed person, a member of other organizations included. A suspended organization's invitations open nothing: its
 * suspension stops it. Nothing here is told to anyone but the address's owner: the
 * form answers the same with or without a matching token.
 */
@Component
class OpenInvitations(
    private val invitations: OrgInvitationRepository,
    private val invitationProjects: OrgInvitationProjectRepository,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val users: UserRepository,
) {
    /** Whether [token] names an open invitation of [email] (trimmed, any case): the sign-up form's way past CLOSED. */
    @Transactional(readOnly = true)
    fun admits(
        token: String?,
        email: String,
    ): Boolean {
        val hash = token?.takeIf { it.isNotBlank() }?.let(EmailTokens::hashOf) ?: return false
        val invitation = invitations.findByTokenHash(hash) ?: return false
        if (!invitation.isOpenAt(Instant.now()) || invitation.email != AccountCreation.normalized(email)) return false
        return activeOf(listOf(invitation)).isNotEmpty()
    }

    /** Whether [email] has an open invitation of any ACTIVE organization: a Google newcomer's way past CLOSED. */
    @Transactional(readOnly = true)
    fun existFor(email: String): Boolean = activeOf(invitations.findOpenByEmail(AccountCreation.normalized(email), Instant.now())).isNotEmpty()

    /**
     * [email]'s open invitations of ACTIVE organizations, oldest first, as `/api/auth/me` lists them: the
     * organization, the inviter's name, the role, the live projects with their roles, the expiry — no token, no inviter's
     * address. The invitations of the organizations [except] names — the person's own already, whose accept would only
     * answer that they are a member — are left out.
     */
    @Transactional(readOnly = true)
    fun of(
        email: String,
        except: Set<UUID> = emptySet(),
    ): List<InvitationSummary> {
        val open = invitations.findOpenByEmail(AccountCreation.normalized(email), Instant.now()).filter { it.orgId !in except }
        val active = activeOf(open)
        val listed = open.filter { it.orgId in active }
        if (listed.isEmpty()) return emptyList()
        val inviterIds = listed.mapNotNull { it.invitedBy }.distinct()
        val inviters = if (inviterIds.isEmpty()) emptyMap() else users.findWithRolesByIdIn(inviterIds).associateBy { it.id!! }
        return listed.map { invitation ->
            InvitationSummary(
                id = invitation.id.toString(),
                organizationName = active.getValue(invitation.orgId).name,
                invitedBy = invitation.invitedBy?.let(inviters::get)?.let(InvitationService::nameOf),
                orgRole = if (invitation.isManager) OrgRole.MANAGER else OrgRole.MEMBER,
                projects = projectsOf(invitation, projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(invitation.orgId)),
                expiresAt = invitation.expiresAt,
            )
        }
    }

    /** The ACTIVE organizations of invitations [open], by id: none read when there are none. */
    private fun activeOf(open: List<OrgInvitation>): Map<UUID, Organization> {
        if (open.isEmpty()) return emptyMap()
        val orgIds = open.map { it.orgId }.distinct()
        return organizations.findAllById(orgIds).filter { it.status == OrganizationStatus.ACTIVE }.associateBy { it.id!! }
    }

    /** The [live] projects [invitation] gives, in the organization's order, with their roles: no id. */
    fun projectsOf(
        invitation: OrgInvitation,
        live: List<Project>,
    ): List<InvitationProjectSummary> {
        val byId = invitationProjects.findWithRolesByInvitationIdIn(listOf(invitation.id!!)).associateBy { it.projectId }
        return live.mapNotNull { project ->
            byId[project.id]?.let { grant ->
                InvitationProjectSummary(
                    project.key,
                    project.name,
                    grant.roles
                        .map { it.name }
                        .filter { it in Roles.PROJECT_ROLES }
                        .sorted(),
                )
            }
        }
    }
}
