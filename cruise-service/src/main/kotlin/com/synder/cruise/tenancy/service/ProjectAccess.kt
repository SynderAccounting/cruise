package com.synder.cruise.tenancy.service

import com.synder.cruise.tenancy.domain.Project

data class ProjectAccess(
    val project: Project,
    val roles: Set<String>,
)
