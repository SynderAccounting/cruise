package com.synder.cruise.tenancy.service

import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization

/** A person's place in an organization: the organization, their membership, the projects they reach. */
data class Membership(
    val organization: Organization,
    val member: OrgMember,
    val projects: List<ProjectAccess>,
)
