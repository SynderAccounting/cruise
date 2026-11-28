package com.synder.cruise.security.service

import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantRefusal
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The project a person opened last, remembered twice: of all their organizations (`users.last_project_id`) — the
 * portal opens it after sign-in, and a request of theirs that names no project runs in it while they still reach it
 * ([TenantAccessService.decide]) — and of the project's own organization (`org_members.last_project_id`), which the
 * switcher opens when the person picks that organization.
 */
@Service
class LastProjectService(
    private val tenantAccessService: TenantAccessService,
    private val users: UserRepository,
    private val members: OrgMemberRepository,
) {
    /**
     * Remembers [projectId] as the project [email] opened last, and as their last in its organization, when they reach it;
     * answers why not otherwise, and then remembers nothing. [email] is the signed-in principal's name, as [TenantAccessService]
     * takes it. Their memberships of other organizations keep their own.
     */
    @Transactional
    fun remember(
        email: String,
        projectId: UUID,
    ): TenantRefusal? {
        val decision = tenantAccessService.decide(email, projectId.toString())
        if (decision is AccessDecision.Refused) return decision.refusal
        // Asked by its id, which another project's key could spell as well: only the project itself is remembered.
        val tenant = (decision as AccessDecision.Granted).grant.tenant
        if (tenant?.projectId != projectId) return TenantRefusal(TenantRefusal.NO_PROJECT_ACCESS, "You have no access to this project")
        users.updateLastProjectId(email, projectId)
        members.updateLastProjectId(tenant.orgId, email, projectId)
        return null
    }
}
