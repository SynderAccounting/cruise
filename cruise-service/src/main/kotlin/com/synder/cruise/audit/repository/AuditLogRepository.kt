package com.synder.cruise.audit.repository

import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import java.time.Instant
import java.util.UUID
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface AuditLogRepository : JpaRepository<AuditLog, UUID> {
    @Query(
        """
        SELECT a FROM AuditLog a
        WHERE (:username IS NULL OR a.username = :username)
        AND (:module IS NULL OR a.module = :module)
        AND (:action IS NULL OR a.action LIKE %:action%)
        AND (:orgId IS NULL OR a.orgId = :orgId)
        ORDER BY a.timestamp DESC
    """,
    )
    fun findFiltered(
        username: String?,
        module: String?,
        action: String?,
        orgId: UUID?,
        pageable: Pageable,
    ): Page<AuditLog>

    /**
     * An organization's log as its Audit log page reads it: [findFiltered]'s filters, plus [outcome], the rows from [from] on,
     * and [q] — "" for none, else a lower-case `%…%` pattern — matched against who, the action and the details (the summary
     * and the context, a task's key among them).
     */
    @Query(
        """
        SELECT a FROM AuditLog a
        WHERE (:username IS NULL OR a.username = :username)
        AND (:module IS NULL OR a.module = :module)
        AND (:action IS NULL OR a.action LIKE %:action%)
        AND (:orgId IS NULL OR a.orgId = :orgId)
        AND (:outcome IS NULL OR a.outcome = :outcome)
        AND a.timestamp >= :from
        AND (:q = '' OR LOWER(a.username) LIKE :q OR LOWER(a.action) LIKE :q OR LOWER(COALESCE(a.details, '')) LIKE :q)
        ORDER BY a.timestamp DESC
    """,
    )
    fun findFeed(
        username: String?,
        module: String?,
        action: String?,
        orgId: UUID?,
        outcome: AuditOutcome?,
        from: Instant,
        q: String,
        pageable: Pageable,
    ): Page<AuditLog>

    /**
     * The platform's own log: the rows that belong to no organization, and only those — the `IS NULL` is written
     * here, never a parameter, as [findFiltered] would answer every organization's rows for a null one. Filtered by who,
     * module, action (a part of its name), [outcome], and [targetOrg]: the actions taken on that organization.
     */
    @Query(
        """
        SELECT a FROM AuditLog a
        WHERE a.orgId IS NULL
        AND (:username IS NULL OR a.username = :username)
        AND (:module IS NULL OR a.module = :module)
        AND (:action IS NULL OR a.action LIKE %:action%)
        AND (:outcome IS NULL OR a.outcome = :outcome)
        AND (:targetOrg IS NULL OR (a.targetEntity = 'organization' AND a.targetId = :targetOrg))
        ORDER BY a.timestamp DESC
    """,
    )
    fun findPlatform(
        username: String?,
        module: String?,
        action: String?,
        outcome: AuditOutcome?,
        targetOrg: String?,
        pageable: Pageable,
    ): Page<AuditLog>
}
