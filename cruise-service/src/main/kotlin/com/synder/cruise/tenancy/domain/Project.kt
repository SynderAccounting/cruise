package com.synder.cruise.tenancy.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * The unit of work inside an organization, and the boundary of the data: its tasks, repositories, agents and settings
 * are its own. [storageKey] names its directory under the repositories' base, `.projects/{storageKey}`; empty means the
 * base itself (the root project's). It is lowercase letters, digits and hyphens (the database's `ck_projects_storage_key`).
 *
 * `@DynamicUpdate`: a write sets the columns it changed and no others, so a rename that read the project before an archive
 * committed sets its name and leaves the archive alone.
 */
@Entity
@Table(name = "projects")
@DynamicUpdate
class Project(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(nullable = false, length = 40)
    val key: String,
    @Column(nullable = false, length = 200)
    var name: String,
    @Column(name = "storage_key", nullable = false, unique = true, length = 63, updatable = false)
    val storageKey: String,
    @Column(name = "archived_at")
    var archivedAt: Instant? = null,
    @Column(name = "created_by")
    val createdBy: UUID? = null,
    /** Who archived it, while [archivedAt] says it is; null otherwise, and once their account is deleted. */
    @Column(name = "archived_by")
    var archivedBy: UUID? = null,
    /**
     * Whether the project follows its organization's QA: true unless a manager switched QA off for it. A
     * project has QA when its organization has it and this says so ([com.synder.cruise.delivery.service.QaFeature]).
     */
    @Column(name = "qa_enabled", nullable = false)
    var qaEnabled: Boolean = true,
) : BaseEntity()
