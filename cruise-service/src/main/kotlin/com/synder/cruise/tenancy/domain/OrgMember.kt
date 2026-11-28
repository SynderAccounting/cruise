package com.synder.cruise.tenancy.domain

import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.util.UUID

/** A person's membership of an organization; [role] is MANAGER or nothing. Since when: [createdAt]. */
@Entity
@Table(name = "org_members")
class OrgMember(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "role_id")
    var role: Role? = null,
    @Column(name = "invited_by")
    val invitedBy: UUID? = null,
    /**
     * The project of this organization the person opened last: picking the organization in the switcher opens
     * it. Written by `OrgMemberRepository.updateLastProjectId` alone — mapped `insertable = false, updatable = false`, as
     * `users.last_project_id` is, so a stale `save` of this membership (a role changed meanwhile) never writes it back.
     */
    @Column(name = "last_project_id", insertable = false, updatable = false)
    var lastProjectId: UUID? = null,
) : BaseEntity() {
    val isManager: Boolean get() = role?.name == Roles.MANAGER
}
