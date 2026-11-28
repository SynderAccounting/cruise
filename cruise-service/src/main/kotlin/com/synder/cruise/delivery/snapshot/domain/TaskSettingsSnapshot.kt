package com.synder.cruise.delivery.snapshot.domain

import com.synder.cruise.delivery.snapshot.repository.TaskSettingsSnapshotRepository
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.TenantId

/**
 * One version of the settings a task runs on: the task-scoped settings' values, each with the level it came
 * from ([settingValues], `{key: {value, from}}`), and which template of each prompt key was in force ([prompts],
 * `{KEY: {source, version | hash}}`). Append-only: a row is written once, by [TaskSettingsSnapshotRepository.insertFirst]
 * or [TaskSettingsSnapshotRepository.insertNext], and never changed — the entity only reads it. A task's rows go with the
 * task.
 */
@Entity
@Table(name = "task_settings")
@Immutable
class TaskSettingsSnapshot(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Column(nullable = false, updatable = false)
    val version: Int,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    val reason: SnapshotReason,
    @Column(name = "setting_values", nullable = false, updatable = false, columnDefinition = "jsonb")
    val settingValues: String,
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    val prompts: String,
    /** The keys this version changed from the one before it; empty for version 1. */
    @Column(name = "changed_keys", nullable = false, updatable = false, columnDefinition = "jsonb")
    val changedKeys: String = "[]",
    /** Who started the task; null for a start nobody pressed — the autopilot, the queue, a Jira auto-start, a run record. */
    @Column(name = "created_by", updatable = false)
    val createdBy: String? = null,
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
