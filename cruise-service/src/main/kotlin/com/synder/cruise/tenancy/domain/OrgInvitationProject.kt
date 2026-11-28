package com.synder.cruise.tenancy.domain

import com.synder.cruise.security.domain.Role
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToMany
import jakarta.persistence.Table
import java.util.UUID

/**
 * One project an invitation gives, with the roles the person is to hold there (PROJECT_MANAGER, LEAD, DEVELOPER, QA, PRODUCT_OWNER —
 * any, or none): what accepting adds as a [ProjectMember]. Its project's deletion takes it away; an archived project's is skipped at
 * accept.
 */
@Entity
@Table(name = "org_invitation_projects")
class OrgInvitationProject(
    @Column(name = "invitation_id", nullable = false, updatable = false)
    val invitationId: UUID,
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "org_invitation_project_roles",
        joinColumns = [JoinColumn(name = "invitation_project_id")],
        inverseJoinColumns = [JoinColumn(name = "role_id")],
    )
    val roles: MutableSet<Role> = mutableSetOf(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
)
