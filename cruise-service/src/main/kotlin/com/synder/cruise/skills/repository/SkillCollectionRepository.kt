package com.synder.cruise.skills.repository

import com.synder.cruise.skills.domain.SkillCollection
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SkillCollectionRepository : JpaRepository<SkillCollection, UUID> {
    fun findByOrgIdOrderByInstalledAtAsc(orgId: UUID): List<SkillCollection>

    fun countByOrgId(orgId: UUID): Long

    fun findByIdAndOrgId(
        id: UUID,
        orgId: UUID,
    ): SkillCollection?

    /** The bytes the files of the organization's collections take, but collection [except]'s. */
    @Query("SELECT coalesce(sum(c.sizeBytes), 0) FROM SkillCollection c WHERE c.orgId = :orgId AND c.id <> :except")
    fun sizeOfOthers(
        @Param("orgId") orgId: UUID,
        @Param("except") except: UUID,
    ): Long

    /** Keeps [commit] as the newest commit collection [id]'s source would install, read [at]; nothing else of the row is written. */
    @Modifying
    @Query("UPDATE SkillCollection c SET c.newestCommit = :commit, c.checkedAt = :at WHERE c.id = :id")
    fun recordCheck(
        @Param("id") id: UUID,
        @Param("commit") commit: String,
        @Param("at") at: Instant,
    ): Int

    /** Whether the organization has a collection called [name], in any case. */
    @Query("SELECT count(c) > 0 FROM SkillCollection c WHERE c.orgId = :orgId AND lower(c.name) = lower(:name)")
    fun existsByOrgIdAndNameIgnoreCase(
        @Param("orgId") orgId: UUID,
        @Param("name") name: String,
    ): Boolean
}
