package com.synder.cruise.security.repository

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import java.time.Instant
import java.util.UUID
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface UserRepository : JpaRepository<User, UUID> {
    fun findByEmail(email: String): User?

    /**
     * Locks account [id]'s row until the transaction ends — `FOR NO KEY UPDATE`, which the foreign keys naming the account
     * do not wait for — and answers its id; null when there is none. Both ways a membership is made take it before they look
     * at what the person holds — a new organization's transaction
     * ([com.synder.cruise.security.service.OrganizationOnboardingService]), which counts the organizations they created, and an
     * invitation's accept ([com.synder.cruise.security.service.InvitationAcceptanceService]) — so they take turns per person, and
     * the second sees what the first made: what keeps a person to the limit of organizations they create. A platform
     * admin's action on the account takes it last, after the rows its guards count
     * ([com.synder.cruise.security.service.AdminPeopleService]), and so does a change on the Members page
     * ([com.synder.cruise.security.service.MemberService.update]), before its checks of the person's other organizations.
     * Must run inside a transaction.
     */
    @Query(value = "SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    fun lockById(
        @Param("id") id: UUID,
    ): UUID?

    fun existsByEmail(email: String): Boolean

    /**
     * Whether [email] names a user who exists and is enabled, ignoring case: an agent's owner is an email someone typed,
     * and wherever the portal compares owners, an email's case is not its identity. Folded with `lower()`, the function of
     * the unique index `uq_users_email_lower` — not a derived `IgnoreCase` query, which folds with `upper()`:
     * some letters do not survive that the same way (`ſ` upper-cases to `S` but lower-cases to itself), so it could say
     * yes for an address only `upper()` folds onto another, one the index tells apart (see [findAllByEmailInAnyCase]).
     */
    @Query("SELECT CASE WHEN COUNT(u) > 0 THEN true ELSE false END FROM User u WHERE lower(u.email) = lower(:email) AND u.enabled = true")
    fun existsByEmailIgnoreCaseAndEnabledTrue(
        @Param("email") email: String,
    ): Boolean

    /**
     * Every user whose email is [email] in any case — for an address someone typed, which an email's case does not identify.
     * Both sides are folded with `lower()`, the function of the unique index `uq_users_email_lower`: the lookup is
     * the index's own, so the index serves it and it finds one account at most. A derived `IgnoreCase` query folds with
     * `upper()`, which some letters do not survive the same way — `ſ` upper-cases to `S` but lower-cases to itself — so it
     * could find two accounts the index tells apart.
     */
    @Query("SELECT u FROM User u WHERE lower(u.email) = lower(:email)")
    fun findAllByEmailInAnyCase(
        @Param("email") email: String,
    ): List<User>

    /**
     * The users [ids] names with their roles, in one statement: `findAllById` would load each user's roles with a
     * statement of its own (they are EAGER).
     */
    @Query("SELECT u FROM User u LEFT JOIN FETCH u.roles WHERE u.id IN :ids")
    fun findWithRolesByIdIn(
        @Param("ids") ids: Collection<UUID>,
    ): List<User>

    /** The project [email] opened last, as [updateLastProjectId] remembered it; null when none is, or nobody has the email. */
    @Query("SELECT u.lastProjectId FROM User u WHERE u.email = :email")
    fun findLastProjectIdByEmail(
        @Param("email") email: String,
    ): UUID?

    /**
     * Remembers [projectId] as the project [email] opened last, in one statement that changes nothing else of the account —
     * not its `updated_at` either: opening a project is no change to the person. Answers how many accounts it changed.
     */
    @Modifying
    @Transactional
    @Query("UPDATE User u SET u.lastProjectId = :projectId WHERE u.email = :email")
    fun updateLastProjectId(
        @Param("email") email: String,
        @Param("projectId") projectId: UUID,
    ): Int

    /**
     * Forgets the project account [userId] opened last when it is one of organization [orgId]'s — they are leaving it — in
     * one statement that changes nothing else of the account, as [updateLastProjectId]. Answers how many accounts it changed.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "UPDATE users SET last_project_id = NULL WHERE id = :userId AND last_project_id IN (SELECT id FROM projects WHERE org_id = :orgId)",
        nativeQuery = true,
    )
    fun clearLastProjectInOrganization(
        @Param("userId") userId: UUID,
        @Param("orgId") orgId: UUID,
    ): Int

    /**
     * Confirms the address of account [id] at [at], unless it is confirmed already. Answers 1 when this call confirmed it,
     * 0 when it was confirmed before (or there is no such account). Like [changePassword], [takeOverUnconfirmed], [disable] and
     * [enable] — the writes of a mailed link, of Google's pre-hijack rule and of the switch on an account — one statement that
     * changes its own columns alone, never the whole row of an account read before: a disable or a profile saved meanwhile
     * stands.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.emailVerifiedAt = :at, u.updatedAt = :at WHERE u.id = :id AND u.emailVerifiedAt IS NULL")
    fun confirmAddress(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Sets [hash] as the password of account [id], its credentials changed at [at]: the version goes up by one in this same
     * statement, so the portal's tokens made before are refused from then on
     * ([com.synder.cruise.security.jwt.CredentialsVersion]). Answers how many accounts it changed.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        "UPDATE User u SET u.password = :hash, u.credentialsVersion = u.credentialsVersion + 1, u.credentialsChangedAt = :at, " +
            "u.updatedAt = :at WHERE u.id = :id",
    )
    fun changePassword(
        @Param("id") id: UUID,
        @Param("hash") hash: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * The pre-hijack rule's take-over: clears the password of account [id] — someone else chose it — changing
     * its credentials (the version goes up by one), and confirms its address, all at [at] — unless its address is confirmed
     * already. Answers 1 when this call took the account over.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        "UPDATE User u SET u.password = NULL, u.credentialsVersion = u.credentialsVersion + 1, u.credentialsChangedAt = :at, " +
            "u.emailVerifiedAt = :at, u.updatedAt = :at WHERE u.id = :id AND u.emailVerifiedAt IS NULL",
    )
    fun takeOverUnconfirmed(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Disables account [id] at [at], changing its credentials in the same statement — the version goes up by one — so its
     * tokens made before stay refused once it is enabled again. Every way an account is disabled
     * goes through here, never through a save of the account, which writes no version. Answers how many accounts it changed.
     */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query(
        "UPDATE User u SET u.enabled = false, u.disabledByPlatform = :byPlatform, u.credentialsVersion = u.credentialsVersion + 1, " +
            "u.credentialsChangedAt = :at, u.updatedAt = :at WHERE u.id = :id",
    )
    fun disable(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
        /** A platform admin disables it: then only a platform admin enables it again ([User.disabledByPlatform]). */
        @Param("byPlatform") byPlatform: Boolean,
    ): Int

    /** Enables account [id] at [at]; its tokens made before it was disabled stay refused ([disable]). Answers how many it changed. */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.enabled = true, u.disabledByPlatform = false, u.updatedAt = :at WHERE u.id = :id")
    fun enable(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Records that a platform admin disabled account [id], which a manager had disabled already: from now only a platform admin
     * enables it again ([User.disabledByPlatform]). Answers how many accounts it changed.
     */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.disabledByPlatform = true, u.updatedAt = :at WHERE u.id = :id AND u.enabled = false")
    fun markDisabledByPlatform(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Stamps account [email] (as stored) as seen now — its tokens were just issued — unless it was within the hour: a busy
     * person writes at most hourly. One statement that changes this column alone, not `updated_at` either: being
     * seen is no change to the account. It never waits: a row another transaction holds — a change of the account under way,
     * maybe the very one the sign-in runs in — is skipped (`SKIP LOCKED`), the stamp being best-effort. Answers how many
     * accounts it stamped.
     */
    @Modifying
    @Query(
        value = """
            UPDATE users SET last_seen_at = now()
             WHERE id = (SELECT id FROM users WHERE email = :email AND (last_seen_at IS NULL OR last_seen_at < now() - interval '1 hour')
                           FOR NO KEY UPDATE SKIP LOCKED)
        """,
        nativeQuery = true,
    )
    fun stampLastSeen(
        @Param("email") email: String,
    ): Int

    /**
     * One page of every account on the platform for its admin panel's People page, one row per account
     * however many organizations it belongs to — their memberships are read apart
     * ([com.synder.cruise.tenancy.repository.OrgMemberRepository.findOrganizationsOfUsers]) — with whether it is a platform
     * ADMIN or a demo account: one statement. [pattern] is a lower-case `LIKE` pattern (`!` escapes) matched against the address and the
     * name; [orgId] keeps the people of one organization, among their others, [noOrganization] those in none; [adminsOnly]
     * and [disabledOnly] what they say. Platform admins first, then by address.
     */
    @Query(
        value = """
            SELECT u.id AS id, u.email AS email, u.firstName AS firstName, u.lastName AS lastName, u.authProvider AS authProvider,
                   u.emailVerifiedAt AS emailVerifiedAt, u.enabled AS enabled, u.createdAt AS createdAt, u.lastSeenAt AS lastSeenAt,
                   CASE WHEN ar.id IS NULL THEN false ELSE true END AS platformAdmin,
                   CASE WHEN dr.id IS NULL THEN false ELSE true END AS demo
              FROM User u
              LEFT JOIN u.roles ar ON ar.name = 'ADMIN'
              LEFT JOIN u.roles dr ON dr.name = 'DEMO'
             WHERE (:pattern IS NULL OR lower(u.email) LIKE :pattern ESCAPE '!'
                    OR lower(concat(coalesce(u.firstName, ''), ' ', coalesce(u.lastName, ''))) LIKE :pattern ESCAPE '!')
               AND (:orgId IS NULL OR EXISTS (SELECT 1 FROM OrgMember m WHERE m.userId = u.id AND m.orgId = :orgId))
               AND (:noOrganization = false OR NOT EXISTS (SELECT 1 FROM OrgMember m WHERE m.userId = u.id))
               AND (:adminsOnly = false OR ar.id IS NOT NULL)
               AND (:disabledOnly = false OR u.enabled = false)
             ORDER BY CASE WHEN ar.id IS NULL THEN 1 ELSE 0 END, lower(u.email)
        """,
        countQuery = """
            SELECT count(u) FROM User u
              LEFT JOIN u.roles ar ON ar.name = 'ADMIN'
             WHERE (:pattern IS NULL OR lower(u.email) LIKE :pattern ESCAPE '!'
                    OR lower(concat(coalesce(u.firstName, ''), ' ', coalesce(u.lastName, ''))) LIKE :pattern ESCAPE '!')
               AND (:orgId IS NULL OR EXISTS (SELECT 1 FROM OrgMember m WHERE m.userId = u.id AND m.orgId = :orgId))
               AND (:noOrganization = false OR NOT EXISTS (SELECT 1 FROM OrgMember m WHERE m.userId = u.id))
               AND (:adminsOnly = false OR ar.id IS NOT NULL)
               AND (:disabledOnly = false OR u.enabled = false)
        """,
    )
    fun findPeople(
        @Param("pattern") pattern: String?,
        @Param("orgId") orgId: UUID?,
        @Param("noOrganization") noOrganization: Boolean,
        @Param("adminsOnly") adminsOnly: Boolean,
        @Param("disabledOnly") disabledOnly: Boolean,
        pageable: Pageable,
    ): Page<PersonRow>

    /** Account [id] as [findPeople] reads one, as it is now in the database; null when there is none. */
    @Query(
        """
            SELECT u.id AS id, u.email AS email, u.firstName AS firstName, u.lastName AS lastName, u.authProvider AS authProvider,
                   u.emailVerifiedAt AS emailVerifiedAt, u.enabled AS enabled, u.createdAt AS createdAt, u.lastSeenAt AS lastSeenAt,
                   CASE WHEN ar.id IS NULL THEN false ELSE true END AS platformAdmin,
                   CASE WHEN dr.id IS NULL THEN false ELSE true END AS demo
              FROM User u
              LEFT JOIN u.roles ar ON ar.name = 'ADMIN'
              LEFT JOIN u.roles dr ON dr.name = 'DEMO'
             WHERE u.id = :id
        """,
    )
    fun findPerson(
        @Param("id") id: UUID,
    ): PersonRow?

    /** How many enabled accounts hold platform role [roleName]: the last-admin guard counts the enabled ADMINs. */
    @Query("SELECT count(u) FROM User u JOIN u.roles r WHERE r.name = :roleName AND u.enabled = true")
    fun countEnabledByRoleName(
        @Param("roleName") roleName: String,
    ): Long

    /** One account of [findPeople]'s page, without its organizations. */
    interface PersonRow {
        val id: UUID
        val email: String
        val firstName: String?
        val lastName: String?
        val authProvider: AuthProvider
        val emailVerifiedAt: Instant?
        val enabled: Boolean
        val createdAt: Instant?
        val lastSeenAt: Instant?
        val platformAdmin: Boolean
        val demo: Boolean
    }

    /** The credentials version of account [id] as it is now ([User.credentialsVersion]); null when there is no such account. */
    @Query("SELECT u.credentialsVersion FROM User u WHERE u.id = :id")
    fun findCredentialsVersionById(
        @Param("id") id: UUID,
    ): Int?
}
