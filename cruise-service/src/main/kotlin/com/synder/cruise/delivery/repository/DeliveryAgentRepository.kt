package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface DeliveryAgentRepository : JpaRepository<DeliveryAgent, UUID> {
    fun findByTokenHashAndStatus(
        tokenHash: String,
        status: AgentStatus,
    ): DeliveryAgent?

    fun findByName(name: String): DeliveryAgent?

    fun existsByName(name: String): Boolean

    /**
     * Marks agent [id] seen at [at]: its `last_seen_at`, and [at] as the row's last write as a save's would be — nothing else.
     * Saving the agent as its token's lookup found it would write the whole row back, over whatever a person changed in
     * between: a manager disabling it, a new token. Answers how many agents it stamped: 1, or 0 for one that is gone or not
     * the current project's.
     */
    @Modifying
    @Transactional
    @Query("UPDATE DeliveryAgent a SET a.lastSeenAt = :at, a.updatedAt = :at WHERE a.id = :id")
    fun stampLastSeen(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Keeps what agent [id] said it has — its [skills], one per line, and its [engine] — said [at], and nothing else, for the
     * reason [stampLastSeen] writes the one column. Answers how many agents it wrote: 1, or 0 for one that is gone or not the
     * current project's.
     */
    @Modifying
    @Transactional
    @Query("UPDATE DeliveryAgent a SET a.reportedSkills = :skills, a.reportedEngine = :engine, a.skillsReportedAt = :at WHERE a.id = :id")
    fun recordSkills(
        @Param("id") id: UUID,
        @Param("skills") skills: String,
        @Param("engine") engine: String?,
        @Param("at") at: Instant,
    ): Int

    /**
     * Disables the active agents [ownerEmail] owns (any case) in organization [orgId]'s projects, archived ones included —
     * they are leaving it. One statement across its projects, whatever project the caller works in: native, so no tenant
     * narrows it. Answers how many it disabled.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
            UPDATE delivery_agents SET status = 'DISABLED', updated_at = :at
             WHERE project_id IN (SELECT id FROM projects WHERE org_id = :orgId)
               AND lower(owner_email) = lower(:ownerEmail) AND status = 'ACTIVE'
        """,
        nativeQuery = true,
    )
    fun disableOwnedInOrganization(
        @Param("orgId") orgId: UUID,
        @Param("ownerEmail") ownerEmail: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * How many agents organization [orgId]'s projects have, archived ones included, by status — the platform admin panel's
     * count: one native statement with the organization named, so no tenant is needed and none narrows it. Each
     * row is a status's name and its count; a status no agent has is not listed.
     */
    @Query(
        value = """
            SELECT a.status AS status, count(*) AS agents FROM delivery_agents a JOIN projects p ON p.id = a.project_id
             WHERE p.org_id = :orgId GROUP BY a.status
        """,
        nativeQuery = true,
    )
    fun countByStatusInOrganization(
        @Param("orgId") orgId: UUID,
    ): List<AgentStatusCount>

    /** One status's count of [countByStatusInOrganization]. */
    interface AgentStatusCount {
        val status: String

        val agents: Long
    }
}
