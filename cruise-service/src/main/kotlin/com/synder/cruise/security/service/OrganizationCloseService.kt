package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.Caller
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import mu.KotlinLogging
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * One of its MANAGERs closing the organization the request runs in, whatever number of projects it has. Everyone goes from
 * it the way a member who leaves goes ([MembershipRemovalService.takeOut]) — so nobody is left in an organization whose
 * pages no longer open, and whoever has no other organization starts again from the welcome page — and it closes the way its
 * last member's leaving closes it ([MembershipRemovalService.close]): ARCHIVED, its projects archived, a running phase
 * stopped once this commits. Final: no page opens it again, and a platform admin may delete it for good
 * ([OrganizationDeletionService]). Its tasks, documents, settings and audit rows stay until then.
 *
 * One transaction on the organization's locked row, every guard checked before the first write. Refused for a demo account,
 * for an organization the platform keeps open ([com.synder.cruise.tenancy.domain.Organization.closesWithLastMember] off) and
 * when the confirmation is not exactly its name.
 */
@Service
class OrganizationCloseService(
    private val organizations: OrganizationRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val membershipRemovalService: MembershipRemovalService,
) {
    /** What closing did: the organization's [name], how many [members] went and how many projects were [archived]. */
    data class Closed(
        val name: String,
        val members: Int,
        val archived: Int,
    )

    @Transactional
    fun close(confirm: String?): Closed {
        Caller.refuseDemo()
        val tenant = TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("You are not a member of any organization")
        val organization = organizations.findByIdForUpdate(tenant.orgId) ?: throw NotFoundException("Organization not found: ${tenant.orgId}")
        if (!organization.closesWithLastMember) throw OrganizationCloseRefusal.keptOpen(organization.name)
        if (confirm != organization.name) throw OrganizationCloseRefusal.confirmationMismatch(organization.name)
        val by = Caller.email()?.let(users::findByEmail)?.id
        val letGo =
            members.findByOrgId(tenant.orgId).count { member ->
                val user = users.findById(member.userId).orElse(null) ?: return@count false
                membershipRemovalService.takeOut(user, member, by)
                true
            }
        val archived = membershipRemovalService.close(organization, by, MembershipRemovalService.CLOSED_BY_MANAGER)
        val closed = Closed(organization.name, letGo, archived)
        AuditNote.set("Closed ${closed.name}: ${closed.members} member(s) taken out, ${closed.archived} project(s) archived")
        logger.info { "Organization ${tenant.orgId} closed by ${Caller.email()}: ${closed.members} member(s), ${closed.archived} project(s)" }
        return closed
    }
}
