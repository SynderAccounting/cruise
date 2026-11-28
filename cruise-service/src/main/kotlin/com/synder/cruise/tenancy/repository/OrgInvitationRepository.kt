package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.OrgInvitation
import jakarta.persistence.LockModeType
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/**
 * The invitations. An address is stored trimmed and in lower case, and every lookup by address takes it so: the
 * open ones are found on the partial indexes of `lower(email)` — PENDING written as a literal, so the planner may use them.
 */
interface OrgInvitationRepository : JpaRepository<OrgInvitation, UUID> {
    /** The invitation whose link's token hashes to [tokenHash] — unique (`uq_org_invitations_token`). */
    fun findByTokenHash(tokenHash: String): OrgInvitation?

    /**
     * The id of the invitation whose link's token hashes to [tokenHash], the row itself not read: what an answer then reads
     * under the row lock ([findByIdForUpdate]) is the row as it is, not a copy read before the lock.
     */
    @Query("SELECT i.id FROM OrgInvitation i WHERE i.tokenHash = :tokenHash")
    fun findIdByTokenHash(
        @Param("tokenHash") tokenHash: String,
    ): UUID?

    /** Invitation [id], its row locked until the transaction ends. Must run inside a transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM OrgInvitation i WHERE i.id = :id")
    fun findByIdForUpdate(
        @Param("id") id: UUID,
    ): OrgInvitation?

    /** Organization [orgId]'s PENDING invitation of [email] (lower case), expired or not: one at most (`uq_org_invitations_open`). */
    @Query(
        "SELECT i FROM OrgInvitation i WHERE i.orgId = :orgId AND lower(i.email) = :email " +
            "AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING",
    )
    fun findPending(
        @Param("orgId") orgId: UUID,
        @Param("email") email: String,
    ): OrgInvitation?

    /** How many invitations organization [orgId] holds open at [now]: PENDING and not expired. */
    @Query(
        "SELECT COUNT(i) FROM OrgInvitation i WHERE i.orgId = :orgId " +
            "AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING AND i.expiresAt > :now",
    )
    fun countOpen(
        @Param("orgId") orgId: UUID,
        @Param("now") now: Instant,
    ): Long

    /**
     * What the Invitations tab may list of organization [orgId], newest first: every PENDING one, expired or not, and those
     * that expired or were declined since [since].
     */
    @Query(
        "SELECT i FROM OrgInvitation i WHERE i.orgId = :orgId " +
            "AND (i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING " +
            "OR (i.status = com.synder.cruise.tenancy.domain.InvitationStatus.EXPIRED AND i.expiresAt >= :since) " +
            "OR (i.status = com.synder.cruise.tenancy.domain.InvitationStatus.DECLINED AND i.statusChangedAt >= :since)) " +
            "ORDER BY i.createdAt DESC",
    )
    fun findListed(
        @Param("orgId") orgId: UUID,
        @Param("since") since: Instant,
    ): List<OrgInvitation>

    /** Every invitation of [email] (lower case) open at [now], of any organization, oldest first: PENDING and not expired. */
    @Query(
        "SELECT i FROM OrgInvitation i WHERE lower(i.email) = :email " +
            "AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING AND i.expiresAt > :now " +
            "ORDER BY i.createdAt",
    )
    fun findOpenByEmail(
        @Param("email") email: String,
        @Param("now") now: Instant,
    ): List<OrgInvitation>

    /**
     * Revokes organization [orgId]'s PENDING invitation of [email] (lower case), expired or not, at [now] as [by]: its person
     * is taken out of the organization, and coming back takes a new invitation. Answers how many: 1 or 0
     * (`uq_org_invitations_open`).
     */
    @Modifying(flushAutomatically = true)
    @Query(
        "UPDATE OrgInvitation i SET i.status = com.synder.cruise.tenancy.domain.InvitationStatus.REVOKED, " +
            "i.statusChangedAt = :now, i.statusChangedBy = :by, i.updatedAt = :now " +
            "WHERE i.orgId = :orgId AND lower(i.email) = :email AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING",
    )
    fun revokePending(
        @Param("orgId") orgId: UUID,
        @Param("email") email: String,
        @Param("now") now: Instant,
        @Param("by") by: UUID?,
    ): Int

    /**
     * Of [emails] (lower case), the ones an invitation of any organization is open to at [now] — PENDING and not expired —
     * in one statement: the People page's "Invitation pending" for the accounts of a page in no organization.
     */
    @Query(
        "SELECT DISTINCT lower(i.email) FROM OrgInvitation i WHERE lower(i.email) IN :emails " +
            "AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING AND i.expiresAt > :now",
    )
    fun findOpenEmails(
        @Param("emails") emails: Collection<String>,
        @Param("now") now: Instant,
    ): List<String>

    /** Whether organization [orgId] ever sent an invitation — whatever became of it. */
    fun existsByOrgId(orgId: UUID): Boolean

    /**
     * Marks invitation [id] EXPIRED at [now] — only while it is PENDING and past its expiry, so a revoke or an accept that
     * ended it meanwhile keeps what it wrote. Answers how many it marked: 1 or 0.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        "UPDATE OrgInvitation i SET i.status = com.synder.cruise.tenancy.domain.InvitationStatus.EXPIRED, " +
            "i.statusChangedAt = :now, i.statusChangedBy = NULL, i.updatedAt = :now " +
            "WHERE i.id = :id AND i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING AND i.expiresAt <= :now",
    )
    fun expireIfPending(
        @Param("id") id: UUID,
        @Param("now") now: Instant,
    ): Int

    /**
     * Marks EXPIRED, at [now], every PENDING invitation whose expiry is before [now] — the daily sweep's housekeeping (every
     * read treats them so already). Answers how many.
     */
    @Modifying
    @Query(
        "UPDATE OrgInvitation i SET i.status = com.synder.cruise.tenancy.domain.InvitationStatus.EXPIRED, " +
            "i.statusChangedAt = :now, i.updatedAt = :now " +
            "WHERE i.status = com.synder.cruise.tenancy.domain.InvitationStatus.PENDING AND i.expiresAt < :now",
    )
    fun expirePast(
        @Param("now") now: Instant,
    ): Int
}
