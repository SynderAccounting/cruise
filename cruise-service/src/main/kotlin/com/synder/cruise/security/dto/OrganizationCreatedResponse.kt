package com.synder.cruise.security.dto

/**
 * A new organization, and its first project — null, with [projectProblem] saying why, when the organization was made but
 * its project was not: the checklist offers to create it.
 */
data class OrganizationCreatedResponse(
    val organization: NewOrganizationResponse,
    val project: ProjectResponse?,
    val projectProblem: String?,
)
