package com.synder.cruise.security.service

import com.synder.cruise.security.domain.User
import com.synder.cruise.tenancy.domain.Organization

/** A new organization and its first project, or why that could not be made ([projectProblem]). */
data class OrganizationCreated(
    val organization: Organization,
    val creator: User,
    val project: CreatedProject?,
    val projectProblem: String?,
)
