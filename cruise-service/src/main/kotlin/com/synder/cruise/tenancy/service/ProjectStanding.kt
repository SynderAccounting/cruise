package com.synder.cruise.tenancy.service

import com.synder.cruise.security.domain.Roles

/** A project a person reaches, with the membership it is reached through: the project's organization's. */
data class ProjectStanding(
    val membership: Membership,
    val access: ProjectAccess,
) {
    /**
     * Roles held in the project, plus MANAGER when they manage the project's own organization. Managing another organization of
     * theirs grants nothing here.
     */
    val roles: Set<String> get() = access.roles + (if (membership.member.isManager) setOf(Roles.MANAGER) else emptySet())
}
