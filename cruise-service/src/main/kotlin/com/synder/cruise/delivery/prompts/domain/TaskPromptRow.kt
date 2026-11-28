package com.synder.cruise.delivery.prompts.domain

import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.TenantId

/**
 * One version of a prompt text written for one task: the template of [promptKey] the task keeps as
 * its own — source [PromptSource.TASK] in its settings snapshot, which names the [version]. Versions count per task and key
 * from 1. Append-only: a row is written once and never changed. A task's rows go with the task.
 */
@Entity
@Table(name = "task_prompts")
@Immutable
class TaskPromptRow(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    /** The [PromptKey]'s name — a later release may add keys, so the column does not list them. */
    @Column(name = "prompt_key", nullable = false, updatable = false, length = 40)
    val promptKey: String,
    @Column(nullable = false, updatable = false)
    val version: Int,
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    val body: String,
    /** The user who wrote it. */
    @Column(name = "created_by", updatable = false)
    val createdBy: UUID? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
) {
    /** The task's project: a project's row, read through the tenant as every project's row is. */
    @TenantId
    @Column(name = "project_id", nullable = false, updatable = false)
    var projectId: UUID? = null
}
