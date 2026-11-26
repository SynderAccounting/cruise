package com.synder.cruise.security.dto

import java.util.UUID

/** With [access], the project is the person's with exactly [roles] (none is access with no role); without, it is taken away. */
data class ProjectAccessChange(
    val projectId: UUID,
    val access: Boolean,
    val roles: List<String> = emptyList(),
)
