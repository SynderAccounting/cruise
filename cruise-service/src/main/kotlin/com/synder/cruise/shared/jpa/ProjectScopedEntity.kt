package com.synder.cruise.shared.jpa

import jakarta.persistence.Column
import jakarta.persistence.MappedSuperclass
import java.util.UUID
import org.hibernate.annotations.TenantId

/**
 * A row of one project's data. Hibernate fills [projectId] from the current tenant when the row is inserted, and adds
 * `project_id = ?` to every query of the entity — JPQL, Criteria, derived — so code reads and writes its project's rows
 * without ever naming the project ([com.synder.cruise.tenancy.ProjectTenantIdentifierResolver]).
 *
 * Native SQL is not filtered: a native query or update must name the project itself, or take only ids that came from a
 * filtered read.
 */
@MappedSuperclass
abstract class ProjectScopedEntity : BaseEntity() {
    @TenantId
    @Column(name = "project_id", nullable = false, updatable = false)
    var projectId: UUID? = null
}
