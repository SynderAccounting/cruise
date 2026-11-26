package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import jakarta.persistence.LockModeType
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface OrganizationRepository : JpaRepository<Organization, UUID> {
    /** Whether an organization has [slug] — a new organization's slug is one no other has. */
    fun existsBySlug(slug: String): Boolean

    /**
     * How many organizations person [createdBy] created that are not in [status] — ARCHIVED, for the limit on the
     * organizations one person may create (`platform.organizations-per-person`).
     */
    fun countByCreatedByAndStatusNot(
        createdBy: UUID,
        status: OrganizationStatus,
    ): Long

    /** The organization whose slug is [slug] — the name its Slack request URLs carry. */
    fun findBySlug(slug: String): Organization?

    /**
     * The organization's row, locked until the transaction ends (PostgreSQL's `FOR NO KEY UPDATE`, as Hibernate writes a
     * pessimistic write lock): the changes that could leave it without an enabled manager take turns here. Must run inside
     * a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Organization o WHERE o.id = :id")
    fun findByIdForUpdate(
        @Param("id") id: UUID,
    ): Organization?
}
