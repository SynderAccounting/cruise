package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * "This item is not this task's work": a person unlinked [externalId] from task [taskId], so no
 * intake links them again — the item becomes a task of its own instead.
 */
@Entity
@Table(name = "task_link_rejections")
class TaskLinkRejection(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val provider: LinkProvider,
    @Column(name = "external_id", nullable = false, length = 200)
    val externalId: String,
    @Column(name = "rejected_by", length = 200)
    val rejectedBy: String? = null,
) : ProjectScopedEntity()
