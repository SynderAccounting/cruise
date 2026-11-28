package com.synder.cruise.security.dto

import jakarta.validation.constraints.Size

/** A change to one person: a field left out stays as it is, and so does a project not listed. */
data class UpdateMemberRequest(
    @field:Size(max = 100)
    val firstName: String? = null,
    @field:Size(max = 100)
    val lastName: String? = null,
    val orgRole: OrgRole? = null,
    val enabled: Boolean? = null,
    val projects: List<ProjectAccessChange>? = null,
)
