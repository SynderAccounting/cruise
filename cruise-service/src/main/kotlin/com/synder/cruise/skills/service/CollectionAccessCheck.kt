package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Component

/** The projects an install or a manager's choice names a collection for, checked against the organization's live projects. */
@Component
class CollectionAccessCheck(
    private val projects: ProjectRepository,
) {
    /** [forProjects] as it is kept: every project named live in [orgId], none named when it is for all of them. */
    fun checked(
        orgId: UUID,
        forProjects: CollectionAccess,
    ): CollectionAccess {
        if (forProjects.allProjects) return CollectionAccess.ALL_PROJECTS
        val live = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId).mapNotNull { it.id }.toSet()
        forProjects.projectIds.firstOrNull { it !in live }?.let { throw SkillRefusal.unknownProject(it) }
        return forProjects
    }
}
