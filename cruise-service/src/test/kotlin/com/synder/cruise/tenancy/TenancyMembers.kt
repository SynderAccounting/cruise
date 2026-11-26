package com.synder.cruise.tenancy

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.util.UUID

/** Makes [user] a member of an organization in integration tests: a MANAGER or not, with roles per project. */
class TenancyMembers(
    private val members: OrgMemberRepository,
    private val projectMembers: ProjectMemberRepository,
    private val roles: RoleRepository,
) {
    fun join(
        user: User,
        orgId: UUID,
        manager: Boolean = false,
        projects: Map<UUID, Set<String>> = emptyMap(),
    ): OrgMember {
        val member =
            members.save(OrgMember(orgId = orgId, userId = user.id!!, role = if (manager) requireNotNull(roles.findByName(Roles.MANAGER)) else null))
        projects.forEach { (projectId, names) ->
            projectMembers.save(
                ProjectMember(
                    projectId = projectId,
                    memberId = member.id!!,
                    roles = names.map { requireNotNull(roles.findByName(it)) }.toMutableSet(),
                ),
            )
        }
        return member
    }
}
