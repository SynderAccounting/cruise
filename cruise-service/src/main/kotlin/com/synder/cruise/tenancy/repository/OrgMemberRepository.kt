package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.OrganizationStatus
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface OrgMemberRepository : JpaRepository<OrgMember, UUID> {
    /**
     * Every membership of person [userId], oldest first (the id breaks a tie): the order in which a request that names no
     * organization looks for its project ([com.synder.cruise.tenancy.service.TenantAccessService]). Empty when they belong to none.
     */
    fun findAllByUserIdOrderByCreatedAtAscIdAsc(userId: UUID): List<OrgMember>

    /**
     * Every membership of the person who signs in as [email], each with its role, oldest first, in one statement however
     * many — the check every request makes ([com.synder.cruise.tenancy.service.TenantAccessService]). Empty when they belong to no
     * organization, or nobody has the email.
     */
    @Query(
        "SELECT m FROM OrgMember m LEFT JOIN FETCH m.role WHERE m.userId = (SELECT u.id FROM User u WHERE u.email = :email) " +
            "ORDER BY m.createdAt, m.id",
    )
    fun findAllByUserEmail(
        @Param("email") email: String,
    ): List<OrgMember>

    /** Person [userId]'s membership of organization [orgId]; null when they are not in it (`uq_org_members_org_user`: one at most). */
    fun findByOrgIdAndUserId(
        orgId: UUID,
        userId: UUID,
    ): OrgMember?

    /** Whether person [userId] belongs to organization [orgId] — without loading the membership. */
    fun existsByOrgIdAndUserId(
        orgId: UUID,
        userId: UUID,
    ): Boolean

    /**
     * Whether person [userId] belongs to an organization in [status], in one statement: a member of an ACTIVE one creates
     * another whatever the sign-up mode ([com.synder.cruise.security.service.OrganizationCreationRule]).
     */
    @Query("SELECT COUNT(m) > 0 FROM OrgMember m JOIN Organization o ON o.id = m.orgId WHERE m.userId = :userId AND o.status = :status")
    fun existsByUserIdAndOrganizationStatus(
        @Param("userId") userId: UUID,
        @Param("status") status: OrganizationStatus,
    ): Boolean

    /** Whether person [userId] belongs to any organization. */
    fun existsByUserId(userId: UUID): Boolean

    /** Whether person [userId] belongs to an organization other than [orgId]. */
    fun existsByUserIdAndOrgIdNot(
        userId: UUID,
        orgId: UUID,
    ): Boolean

    /**
     * The memberships of each person of [userIds], with their organization and role, in one statement however many people:
     * by person, then oldest first. The platform admin panel's People page reads a page of accounts' organizations here.
     */
    @Query(
        """
            SELECT m.userId AS userId, o.id AS orgId, o.name AS orgName, o.status AS orgStatus,
                   o.closesWithLastMember AS orgClosesWithLastMember, r.name AS roleName
              FROM OrgMember m
              JOIN Organization o ON o.id = m.orgId
              LEFT JOIN m.role r
             WHERE m.userId IN :userIds
             ORDER BY m.userId, m.createdAt, m.id
        """,
    )
    fun findOrganizationsOfUsers(
        @Param("userIds") userIds: Collection<UUID>,
    ): List<MembershipRow>

    /** One membership of [findOrganizationsOfUsers]: the person, their organization as it stands, their role in it. */
    interface MembershipRow {
        val userId: UUID
        val orgId: UUID
        val orgName: String
        val orgStatus: OrganizationStatus

        /** The organization's `closes_with_last_member`. */
        val orgClosesWithLastMember: Boolean

        /** MANAGER, or null for a member with no role in the organization. */
        val roleName: String?
    }

    /**
     * Remembers [projectId] as the project the person signed in as [email] opened last in organization [orgId] — the
     * membership's own last project — in one statement that changes nothing else of the membership, not its
     * `updated_at` either. Answers how many memberships it changed: none when they are not in [orgId].
     */
    @Modifying
    @Transactional
    @Query(
        "UPDATE OrgMember m SET m.lastProjectId = :projectId " +
            "WHERE m.orgId = :orgId AND m.userId = (SELECT u.id FROM User u WHERE u.email = :email)",
    )
    fun updateLastProjectId(
        @Param("orgId") orgId: UUID,
        @Param("email") email: String,
        @Param("projectId") projectId: UUID,
    ): Int

    fun findByOrgId(orgId: UUID): List<OrgMember>

    /** How many people belong to [orgId]: Get started's team step is done from two. */
    fun countByOrgId(orgId: UUID): Long

    /**
     * How many members of [orgId] hold role [roleName] on an account that is enabled — the guard that keeps an organization
     * with a MANAGER who can still sign in.
     */
    @Query(
        "SELECT COUNT(m) FROM OrgMember m, User u WHERE u.id = m.userId AND m.orgId = :orgId AND m.role.name = :roleName AND u.enabled = true",
    )
    fun countEnabledByOrgIdAndRoleName(
        @Param("orgId") orgId: UUID,
        @Param("roleName") roleName: String,
    ): Long

    /**
     * Whether the person whose email is [email] (any case, as `uq_users_email_lower` folds it) reaches project [projectId] as a
     * member: their account is enabled, the project is live, its organization ACTIVE and theirs, and they manage it or were
     * given the project — what a request of theirs naming it would be granted, in one statement. A disabled account's
     * requests are refused before [com.synder.cruise.tenancy.service.TenantAccessService.decide] is asked, so it reaches nothing here
     * either: its saved GitHub token never acts for a task. Reads no project's data, so no tenant is needed.
     */
    @Query(
        value = """
            SELECT EXISTS (
              SELECT 1 FROM users u
                JOIN org_members m ON m.user_id = u.id
                JOIN organizations o ON o.id = m.org_id AND o.status = 'ACTIVE'
                JOIN projects p ON p.id = :projectId AND p.org_id = m.org_id AND p.archived_at IS NULL
                LEFT JOIN roles r ON r.id = m.role_id
               WHERE lower(u.email) = lower(:email) AND u.enabled = true
                 AND (r.name = 'MANAGER' OR EXISTS (SELECT 1 FROM project_members pm WHERE pm.member_id = m.id AND pm.project_id = p.id))
            )
        """,
        nativeQuery = true,
    )
    fun reachesProject(
        @Param("email") email: String,
        @Param("projectId") projectId: UUID,
    ): Boolean

    /**
     * Of [emails] (lowercase), those whose person reaches project [projectId] as [reachesProject] has it — lowercase, in one
     * statement however many: the owners of a page of tasks.
     */
    @Query(
        value = """
            SELECT DISTINCT lower(u.email) FROM users u
              JOIN org_members m ON m.user_id = u.id
              JOIN organizations o ON o.id = m.org_id AND o.status = 'ACTIVE'
              JOIN projects p ON p.id = :projectId AND p.org_id = m.org_id AND p.archived_at IS NULL
              LEFT JOIN roles r ON r.id = m.role_id
             WHERE lower(u.email) IN (:emails) AND u.enabled = true
               AND (r.name = 'MANAGER' OR EXISTS (SELECT 1 FROM project_members pm WHERE pm.member_id = m.id AND pm.project_id = p.id))
        """,
        nativeQuery = true,
    )
    fun reachingProject(
        @Param("emails") emails: Collection<String>,
        @Param("projectId") projectId: UUID,
    ): List<String>
}
