package com.synder.cruise.security.service

import com.synder.cruise.tenancy.domain.Project

/** A project just made, and why its directory is missing when it could not be made ([ProjectService.create]). */
data class CreatedProject(
    val project: Project,
    val directoryProblem: String?,
)
