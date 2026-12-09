package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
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
 * Takes a person out of the caller's organization: a MANAGER removing someone ([remove]) or a member leaving ([leave]). One
 * transaction, every guard checked under the organization's row lock before the first write. Its open tasks (archived
 * projects' included) stop naming them as operator (a DONE task keeps the name), their agents there are disabled, their last
 * project there is forgotten, their GitHub tokens for its projects are deleted, and its open invitation to their address is
 * revoked, since it would let them back in. Their membership goes, and with it, by cascade, their project access and roles;
 * their WebSocket sessions close once it commits ([MemberAccessLost]).
 *
 * The account, its other memberships and everything they made (tasks, documents, chats, audit rows, invitations sent) stay.
 * The only member may leave although they are the last manager: the organization closes with them, unless it does not close
 * with its last member ([Organization.closesWithLastMember]).
 */
@Service
class MembershipRemovalService(
    private val organizations: OrganizationRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val tasks: DeliveryTaskRepository,
    private val agents: DeliveryAgentRepository,
    private val invitations: OrgInvitationRepository,
    private val projects: ProjectRepository,
    private val events: ApplicationEventPublisher,
    private val projectTokens: UserProjectTokenRepository,
) {
    /** What one removal did, for the audit note: with [organizationClosed], the organization closed and [projectsArchived]. */
    data class Removed(
        val email: String,
        val openTasksCleared: Int,
        val agentsDisabled: Int,
        val invitationsRevoked: Int = 0,
        val organizationClosed: Boolean = false,
        val projectsArchived: Int = 0,
    ) {
        fun consequences(): String =
            listOfNotNull(
                "owner cleared on $openTasksCleared open task(s)",
                "$agentsDisabled agent(s) disabled",
                "their open invitation revoked".takeIf { invitationsRevoked > 0 },
                "they were its last member, so it is closed and its $projectsArchived project(s) archived".takeIf { organizationClosed },
            ).joinToString("; ")
    }

    @Transactional
    fun remove(userId: UUID): Removed {
        val tenant = requireTenant()
        val organization = lock(tenant)
        val user = users.findById(userId).orElse(null) ?: throw MembershipRefusal.notFound(userId)
        val member = members.findByOrgIdAndUserId(tenant.orgId, userId) ?: throw MembershipRefusal.notFound(userId)
        if (Caller.isSelf(user.email)) throw MembershipRefusal.self()
        if (user.roles.any { it.name == Roles.ADMIN } && !Caller.isAdmin()) {
            throw MembershipRefusal.platformAdmin("remove a platform admin from the organization")
        }
        requireAnotherEnabledManager(user, member, leaving = false)
        return takeOut(user, member, by = Caller.email()?.let(users::findByEmail)?.id).also { removed ->
            AuditNote.set("Removed ${removed.email} from the organization; ${removed.consequences()}")
            logger.info { "Removed ${removed.email} from organization ${tenant.orgId}: ${removed.consequences()}" }
        }
    }

    /**
     * The caller leaves, whatever their role. Members are counted under the organization's row lock, which an invitation's
     * accept takes too, so nobody joins a closing organization.
     */
    @Transactional
    fun leave(): Removed {
        Caller.refuseDemo()
        val tenant = requireTenant()
        val organization = lock(tenant)
        val email = Caller.email() ?: throw AccessDeniedException("Sign in to leave your organization")
        val user = users.findByEmail(email) ?: throw MembershipRefusal.notFound(email)
        val member = members.findByOrgIdAndUserId(tenant.orgId, user.id!!) ?: throw MembershipRefusal.notFound(email)
        val closing = organization.closesWithLastMember && members.countByOrgId(member.orgId) == 1L
        if (!closing) requireAnotherEnabledManager(user, member, leaving = true)
        val removed = takeOut(user, member, by = user.id)
        val left = if (closing) removed.copy(organizationClosed = true, projectsArchived = close(organization, user.id, CLOSED_REASON)) else removed
        AuditNote.set("${left.email} left the organization; ${left.consequences()}")
        logger.info { "${left.email} left organization ${tenant.orgId}: ${left.consequences()}" }
        return left
    }

    /**
     * Takes [user] out of [member]'s organization as a leave or a removal does — and as closing it takes out everyone
     * ([OrganizationCloseService]). Runs in the caller's transaction, on the locked organization row.
     */
    fun takeOut(
        user: User,
        member: OrgMember,
        by: UUID?,
    ): Removed {
        val released = letGo(user, member.orgId, by)
        users.clearLastProjectInOrganization(user.id!!, member.orgId)
        projectTokens.deleteByUserIdInOrganization(user.id!!, member.orgId)
        members.delete(member)
        members.flush()
        events.publishEvent(MemberAccessLost(user.email))
        return released
    }

    /**
     * Lets go of what [user] holds in [orgId] (open tasks, agents, the open invitation) when they leave, are removed or their
     * account is deleted ([AdminPeopleService.deleteAccount]). Runs in the caller's transaction, on the locked organization row.
     */
    fun letGo(
        user: User,
        orgId: UUID,
        by: UUID?,
    ): Removed {
        val now = Instant.now()
        val cleared = tasks.clearOperatorInOrganization(orgId, user.email, now)
        val disabled = agents.disableOwnedInOrganization(orgId, user.email, now)
        val revoked = invitations.revokePending(orgId, AccountCreation.normalized(user.email), now, by)
        return Removed(user.email, cleared, disabled, revoked)
    }

    /**
     * Closes [organization] after its last member went: ARCHIVED with [reason], and its live projects archived; a running phase
     * is stopped once this commits ([OrganizationClosed]). Archived is final: its people's requests, jobs, agents, Slack app and
     * invitations are refused, and a platform admin can neither resume nor suspend it. Runs on the locked organization row.
     */
    fun close(
        organization: Organization,
        by: UUID?,
        reason: String,
    ): Int {
        val now = Instant.now()
        val live = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(organization.id!!)
        live.forEach {
            it.archivedAt = now
            it.archivedBy = by
        }
        projects.saveAll(live)
        organization.status = OrganizationStatus.ARCHIVED
        organization.statusReason = reason
        organization.statusChangedAt = now
        organization.statusChangedBy = by
        organizations.save(organization)
        events.publishEvent(OrganizationClosed(organization.id!!))
        return live.size
    }

    /** [user] goes only while another enabled MANAGER is left; a disabled manager neither counts nor is held back. */
    private fun requireAnotherEnabledManager(
        user: User,
        member: OrgMember,
        leaving: Boolean,
    ) {
        if (!member.isManager || !user.enabled) return
        if (members.countEnabledByOrgIdAndRoleName(member.orgId, Roles.MANAGER) <= 1) throw MembershipRefusal.lastManager(user.email, leaving)
    }

    /** Locks the organization's row until the transaction ends: the changes that could leave it without a manager take turns. */
    private fun lock(tenant: Tenant): Organization = organizations.findByIdForUpdate(tenant.orgId) ?: throw MembershipRefusal.notFound(tenant.orgId)

    private fun requireTenant(): Tenant =
        TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("You are not a member of any organization")

    companion object {
        /** `organizations.status_reason` of an organization its last member closed by leaving it. */
        const val CLOSED_REASON = "Closed by its last member"

        /** `organizations.status_reason` of an organization closed because a platform admin deleted its last member's account. */
        const val CLOSED_ACCOUNT_DELETED = "Closed: its last member's account was deleted"

        /** `organizations.status_reason` of an organization one of its managers closed ([OrganizationCloseService]). */
        const val CLOSED_BY_MANAGER = "Closed by its manager"
    }
}
