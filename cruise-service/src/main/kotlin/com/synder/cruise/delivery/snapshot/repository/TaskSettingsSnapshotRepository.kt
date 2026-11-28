package com.synder.cruise.delivery.snapshot.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface TaskSettingsSnapshotRepository : JpaRepository<TaskSettingsSnapshot, UUID> {
    /** The task's latest version — the one in force; null before its first start. */
    fun findFirstByTaskIdOrderByVersionDesc(taskId: UUID): TaskSettingsSnapshot?

    fun findByTaskIdAndVersion(
        taskId: UUID,
        version: Int,
    ): TaskSettingsSnapshot?

    /** Every version of the task, the first first. */
    fun findByTaskIdOrderByVersionAsc(taskId: UUID): List<TaskSettingsSnapshot>

    /**
     * The current version of each task of the open project that is not in [phase] — the tasks under way that have a snapshot,
     * for [phase] DONE. Read through the tenant, as every project's row is.
     */
    @Query(
        "SELECT s FROM TaskSettingsSnapshot s, DeliveryTask t WHERE t.id = s.taskId AND t.phase <> :phase " +
            "AND s.version = (SELECT max(o.version) FROM TaskSettingsSnapshot o WHERE o.taskId = s.taskId)",
    )
    fun findCurrentOfTasksNotIn(
        @Param("phase") phase: DeliveryPhase,
    ): List<TaskSettingsSnapshot>

    /**
     * Writes [taskId]'s version 1 — unless it has one already: a start and a run record racing each other, or two starts,
     * both write, and the second does nothing instead of failing. A conflict inside the transaction a start is accepted in
     * must not abort it. Native, so it names the task's [projectId] itself. Answers how many rows it wrote: 1, or 0.
     */
    @Modifying
    @Transactional
    @Query(
        value =
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts, created_by) " +
                "VALUES (:taskId, :projectId, 1, :reason, CAST(:settingValues AS jsonb), CAST(:prompts AS jsonb), :createdBy) " +
                "ON CONFLICT (task_id, version) DO NOTHING",
        nativeQuery = true,
    )
    fun insertFirst(
        @Param("taskId") taskId: UUID,
        @Param("projectId") projectId: UUID,
        @Param("reason") reason: String,
        @Param("settingValues") settingValues: String,
        @Param("prompts") prompts: String,
        @Param("createdBy") createdBy: String?,
    ): Int

    /**
     * Writes [taskId]'s version [version], the one after its current — unless somebody wrote it first: two pressing at once
     * both write, and the second does nothing instead of failing, then reads the first one's. [changedKeys] names what it
     * changed from the version before. Answers how many rows it wrote: 1, or 0.
     */
    @Modifying
    @Transactional
    @Query(
        value =
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts, changed_keys, created_by) " +
                "VALUES (:taskId, :projectId, :version, :reason, CAST(:settingValues AS jsonb), CAST(:prompts AS jsonb), " +
                "CAST(:changedKeys AS jsonb), :createdBy) " +
                "ON CONFLICT (task_id, version) DO NOTHING",
        nativeQuery = true,
    )
    fun insertNext(
        @Param("taskId") taskId: UUID,
        @Param("projectId") projectId: UUID,
        @Param("version") version: Int,
        @Param("reason") reason: String,
        @Param("settingValues") settingValues: String,
        @Param("prompts") prompts: String,
        @Param("changedKeys") changedKeys: String,
        @Param("createdBy") createdBy: String?,
    ): Int
}
