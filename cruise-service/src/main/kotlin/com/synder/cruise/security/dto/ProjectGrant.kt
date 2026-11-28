package com.synder.cruise.security.dto

import java.util.UUID

/** A project given to a person, with its roles — on an invitation. */
data class ProjectGrant(
    val projectId: UUID,
    val roles: List<String> = emptyList(),
)
