package com.synder.cruise.tenancy.domain

import com.synder.cruise.security.domain.Role
import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToMany
import jakarta.persistence.Table
import java.util.UUID

/** A member's access to one project, with the roles they hold there (PROJECT_MANAGER, LEAD, DEVELOPER, QA, PRODUCT_OWNER — any, or none). */
@Entity
@Table(name = "project_members")
class ProjectMember(
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @Column(name = "member_id", nullable = false, updatable = false)
    val memberId: UUID,
    @Column(name = "added_by")
    val addedBy: UUID? = null,
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "project_member_roles",
        joinColumns = [JoinColumn(name = "project_member_id")],
        inverseJoinColumns = [JoinColumn(name = "role_id")],
    )
    val roles: MutableSet<Role> = mutableSetOf(),
) : BaseEntity()
