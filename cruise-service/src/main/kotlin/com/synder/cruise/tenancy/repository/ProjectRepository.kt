package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface ProjectRepository : JpaRepository<Project, UUID> {
    /** An organization's projects that are not archived, oldest first. */
    fun findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId: UUID): List<Project>

    /**
     * The projects not archived of every organization of [orgIds], oldest first, in one statement however many
     * organizations: what a person with several memberships reaches is read here ([com.synder.cruise.tenancy.service.TenantAccessService]).
     */
    fun findByOrgIdInAndArchivedAtIsNullOrderByCreatedAtAsc(orgIds: Collection<UUID>): List<Project>

    /** Every project of an organization, archived ones included, oldest first — the Projects page. */
    fun findByOrgIdOrderByCreatedAtAsc(orgId: UUID): List<Project>

    /** Whether the organization has a project with [key] already — an archived one counts: a key is never given twice. */
    fun existsByOrgIdAndKey(
        orgId: UUID,
        key: String,
    ): Boolean

    /** Whether any project, of any organization, has the directory name [storageKey]. */
    fun existsByStorageKey(storageKey: String): Boolean

    /** How many projects organization [orgId] has, archived ones included: what the project cap counts ([com.synder.cruise.security.service.ProjectCap]). */
    fun countByOrgId(orgId: UUID): Long

    /** Every project not archived of every organization in [status] — what the background passes go through. */
    @Query(
        "SELECT p FROM Project p, Organization o WHERE o.id = p.orgId AND o.status = :status AND p.archivedAt IS NULL ORDER BY p.createdAt",
    )
    fun findLive(
        @Param("status") status: OrganizationStatus,
    ): List<Project>

    /**
     * What deleting project [projectId] would take with it, counted (the platform admin panel's preview): its tasks,
     * bug fixes, repositories, agents, chats and source snapshots. One native statement naming the project, so no
     * tenant is needed and none narrows it.
     */
    @Query(
        value = """
            SELECT (SELECT count(*) FROM delivery_tasks WHERE project_id = :projectId) AS "tasks",
                   (SELECT count(*) FROM delivery_bug_fixes WHERE project_id = :projectId) AS "bugFixes",
                   (SELECT count(*) FROM delivery_repos WHERE project_id = :projectId) AS "repositories",
                   (SELECT count(*) FROM delivery_agents WHERE project_id = :projectId) AS "agents",
                   (SELECT count(*) FROM chats WHERE project_id = :projectId) AS "chats",
                   (SELECT count(*) FROM source_snapshots WHERE project_id = :projectId) AS "snapshots"
        """,
        nativeQuery = true,
    )
    fun contentsOf(
        @Param("projectId") projectId: UUID,
    ): ProjectContents

    /** [contentsOf]'s counts. */
    interface ProjectContents {
        val tasks: Long

        val bugFixes: Long

        val repositories: Long

        val agents: Long

        val chats: Long

        val snapshots: Long
    }
}
