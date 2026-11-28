package com.synder.cruise.tenancy.service

import java.util.UUID

/**
 * Whether a person reaches a project as a member, for checks made away from their request (whose GitHub token a task's work
 * runs under, whether an agent's owner still works there), so a person who left stops counting at once.
 */
fun interface ProjectReach {
    /** Whether [email] (any case) reaches [projectId]: an enabled member of its ACTIVE organization who manages it or was given it. */
    fun reaches(
        email: String,
        projectId: UUID,
    ): Boolean
}
