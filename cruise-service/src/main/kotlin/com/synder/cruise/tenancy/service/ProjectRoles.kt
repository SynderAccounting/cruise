package com.synder.cruise.tenancy.service

import java.util.UUID

/**
 * The roles a person holds in a project, for checks made away from their request (a Slack submission), as their own request
 * would carry them: the project's roles, and MANAGER when they run its organization ([ProjectStanding.roles]).
 */
fun interface ProjectRoles {
    /** [email]'s roles in [projectId], [email] spelled as the portal stores it; empty when they do not reach the project. */
    fun rolesIn(
        email: String,
        projectId: UUID,
    ): Set<String>
}
