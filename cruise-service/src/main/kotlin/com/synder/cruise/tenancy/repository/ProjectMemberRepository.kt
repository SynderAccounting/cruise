package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.ProjectMember
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface ProjectMemberRepository : JpaRepository<ProjectMember, UUID> {
    /** Who was given each of [projectIds], in one statement however many — the Projects page's counts; the roles are not read. */
    @Query("SELECT pm.projectId AS projectId, pm.memberId AS memberId FROM ProjectMember pm WHERE pm.projectId IN :projectIds")
    fun findAccessByProjectIdIn(
        @Param("projectIds") projectIds: Collection<UUID>,
    ): List<ProjectAccessRef>

    fun findByMemberId(memberId: UUID): List<ProjectMember>

    /**
     * Member [memberId]'s access to each of [projectIds] that they were given, with its roles, in one statement — however
     * many projects (the eager roles of [findByMemberId] cost a statement per access).
     */
    @Query("SELECT pm FROM ProjectMember pm LEFT JOIN FETCH pm.roles WHERE pm.memberId = :memberId AND pm.projectId IN :projectIds")
    fun findWithRoles(
        @Param("memberId") memberId: UUID,
        @Param("projectIds") projectIds: Collection<UUID>,
    ): List<ProjectMember>

    fun findByProjectIdAndMemberId(
        projectId: UUID,
        memberId: UUID,
    ): ProjectMember?

    /**
     * The access of every member of [memberIds] to each of [projectIds], with its roles, in one statement however many
     * people — the Members page's list.
     */
    @Query(
        "SELECT pm FROM ProjectMember pm LEFT JOIN FETCH pm.roles WHERE pm.memberId IN :memberIds AND pm.projectId IN :projectIds",
    )
    fun findWithRolesByMemberIdIn(
        @Param("memberIds") memberIds: Collection<UUID>,
        @Param("projectIds") projectIds: Collection<UUID>,
    ): List<ProjectMember>
}
