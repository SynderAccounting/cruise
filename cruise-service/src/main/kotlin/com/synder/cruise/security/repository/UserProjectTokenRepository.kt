package com.synder.cruise.security.repository

import com.synder.cruise.security.domain.UserProjectToken
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/** A person's GitHub tokens per project ([UserProjectToken]): read by person and project, never by a tenant. */
interface UserProjectTokenRepository : JpaRepository<UserProjectToken, UUID> {
    /** Person [userId]'s token for project [projectId]; null when they saved none. */
    fun findByUserIdAndProjectId(
        userId: UUID,
        projectId: UUID,
    ): UserProjectToken?

    /**
     * Saves [githubToken] — encrypted already — as person [userId]'s token for project [projectId] in one statement: their
     * row is made, or its token replaced when they have one. Two saves at once make one row, the later one's token kept —
     * never a second row nor a unique-key error (`uq_user_project_tokens`). Answers how many rows it wrote.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
            INSERT INTO user_project_tokens (user_id, project_id, github_token) VALUES (:userId, :projectId, :githubToken)
            ON CONFLICT (user_id, project_id) DO UPDATE SET github_token = EXCLUDED.github_token, updated_at = now()
        """,
        nativeQuery = true,
    )
    fun upsert(
        @Param("userId") userId: UUID,
        @Param("projectId") projectId: UUID,
        @Param("githubToken") githubToken: String,
    ): Int

    /** Deletes person [userId]'s token for project [projectId] in one statement — none is nothing to delete. Answers how many. */
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM UserProjectToken t WHERE t.userId = :userId AND t.projectId = :projectId")
    fun deleteByUserIdAndProjectId(
        @Param("userId") userId: UUID,
        @Param("projectId") projectId: UUID,
    ): Int

    /**
     * Whether the person signed in as [email] saved a token for project [projectId] — one statement, no entity loaded: a
     * delivery list asks it per row.
     */
    @Query(
        "SELECT COUNT(t) > 0 FROM UserProjectToken t WHERE t.projectId = :projectId " +
            "AND t.userId = (SELECT u.id FROM User u WHERE u.email = :email)",
    )
    fun existsForEmail(
        @Param("email") email: String,
        @Param("projectId") projectId: UUID,
    ): Boolean

    /** Of [emails], those whose person saved a token for project [projectId], as [existsForEmail] has it, in one statement. */
    @Query(
        "SELECT u.email FROM User u WHERE u.email IN :emails " +
            "AND EXISTS (SELECT t.id FROM UserProjectToken t WHERE t.userId = u.id AND t.projectId = :projectId)",
    )
    fun emailsWithToken(
        @Param("emails") emails: Collection<String>,
        @Param("projectId") projectId: UUID,
    ): List<String>

    /** The projects person [userId] saved a token for. */
    @Query("SELECT t.projectId FROM UserProjectToken t WHERE t.userId = :userId")
    fun findProjectIdsByUserId(
        @Param("userId") userId: UUID,
    ): List<UUID>

    /** The emails of the people who saved a token for project [projectId]. */
    @Query("SELECT u.email FROM User u WHERE EXISTS (SELECT t.id FROM UserProjectToken t WHERE t.userId = u.id AND t.projectId = :projectId)")
    fun emailsWithTokenFor(
        @Param("projectId") projectId: UUID,
    ): List<String>

    /** Of people [userIds], those who saved a token for project [projectId], in one statement however many. */
    @Query("SELECT t.userId FROM UserProjectToken t WHERE t.projectId = :projectId AND t.userId IN :userIds")
    fun findUserIdsWithToken(
        @Param("projectId") projectId: UUID,
        @Param("userIds") userIds: Collection<UUID>,
    ): List<UUID>

    /** Of [projectIds], each with the people of [userIds] who saved a token for it, in one statement however many. */
    @Query("SELECT t FROM UserProjectToken t WHERE t.projectId IN :projectIds AND t.userId IN :userIds")
    fun findByProjectIdInAndUserIdIn(
        @Param("projectIds") projectIds: Collection<UUID>,
        @Param("userIds") userIds: Collection<UUID>,
    ): List<UserProjectToken>

    /**
     * Deletes person [userId]'s tokens for the projects of organization [orgId] — they are leaving it, or removed from it —
     * in one statement. Answers how many it deleted.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "DELETE FROM user_project_tokens WHERE user_id = :userId AND project_id IN (SELECT id FROM projects WHERE org_id = :orgId)",
        nativeQuery = true,
    )
    fun deleteByUserIdInOrganization(
        @Param("userId") userId: UUID,
        @Param("orgId") orgId: UUID,
    ): Int
}
