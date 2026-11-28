package com.synder.cruise.security.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProjectResponse
import com.synder.cruise.security.dto.ProjectStatus
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * The Projects page's list: an organization's projects, archived ones included, oldest first, with what the page shows of
 * each. The same few statements however many projects: the projects, the organization's members, the access given to its
 * projects, one count of all their tasks — native SQL naming them, so no tenant filter narrows it to the request's project —
 * and the names of who made and who archived them. Not in a transaction: a missing directory is looked for as each project
 * ([ProjectService.directoryProblem]).
 */
@Service
class ProjectListingService(
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val projectMembers: ProjectMemberRepository,
    private val tasks: DeliveryTaskRepository,
    private val users: UserRepository,
    private val projectService: ProjectService,
) {
    fun list(orgId: UUID): List<ProjectResponse> {
        val all = projects.findByOrgIdOrderByCreatedAtAsc(orgId)
        if (all.isEmpty()) return emptyList()
        val ids = all.map { it.id!! }
        val managers = members.findByOrgId(orgId).filter { it.isManager }.mapTo(mutableSetOf()) { it.id!! }
        val given = projectMembers.findAccessByProjectIdIn(ids).groupBy({ it.projectId }, { it.memberId })
        val counts = tasks.countByProjectIdIn(ids).associateBy { it.project }
        val people = all.flatMap { listOfNotNull(it.createdBy, it.archivedBy) }.distinct()
        val names = if (people.isEmpty()) emptyMap() else users.findWithRolesByIdIn(people).associate { it.id!! to nameOf(it) }
        return all.map { project ->
            val id = project.id!!
            val total = counts[id]?.total ?: 0L
            ProjectResponse(
                id = id.toString(),
                key = project.key,
                name = project.name,
                createdAt = project.createdAt,
                createdBy = project.createdBy?.let(names::get),
                archivedAt = project.archivedAt,
                archivedBy = project.archivedBy?.let(names::get),
                members = managers.size + given[id].orEmpty().count { it !in managers },
                tasksInProgress = (counts[id]?.unfinished ?: 0L).toInt(),
                status =
                    when {
                        project.archivedAt != null -> ProjectStatus.ARCHIVED
                        total == 0L -> ProjectStatus.NEW
                        else -> ProjectStatus.ACTIVE
                    },
                directoryProblem = projectService.directoryProblem(project),
                qaEnabled = project.qaEnabled,
            )
        }
    }

    /** Project [projectId] of organization [orgId], as [list] shows it; another organization's is not found. */
    fun get(
        orgId: UUID,
        projectId: UUID,
    ): ProjectResponse = list(orgId).firstOrNull { it.id == projectId.toString() } ?: throw NotFoundException("Project not found: $projectId")

    private fun nameOf(user: User): String = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifEmpty { user.email }
}
