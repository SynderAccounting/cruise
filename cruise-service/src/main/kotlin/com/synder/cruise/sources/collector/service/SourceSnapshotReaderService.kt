package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.dto.CollectorState
import com.synder.cruise.sources.collector.dto.SnapshotDetail
import com.synder.cruise.sources.collector.dto.SnapshotSummary
import com.synder.cruise.sources.collector.dto.SourceItemView
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import java.nio.file.Path
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * Reads a task's snapshots for the people looking at it: the rows, their items, and a file of one — only ever inside that
 * snapshot's folder. The agents' read API reads the same way, by the execution they hold.
 */
@Service
class SourceSnapshotReaderService(
    private val snapshots: SourceSnapshotRepository,
    private val items: SourceItemRepository,
    private val folder: SnapshotFolder,
    private val sources: SourceSettings,
) {
    fun collectorState(): CollectorState =
        runCatching { sources.collector() }.fold(
            onSuccess = { CollectorState(enabled = it.enabled, collectOnPhaseStart = it.collectOnPhaseStart, problem = null) },
            onFailure = { CollectorState(enabled = false, collectOnPhaseStart = false, problem = it.message) },
        )

    /** The task's snapshots, newest first. */
    fun snapshots(taskId: UUID): List<SourceSnapshot> = snapshots.findByTaskIdOrderByNumberDesc(taskId)

    fun snapshot(
        taskId: UUID,
        number: Int,
    ): SourceSnapshot? = snapshots.findByTaskIdAndNumber(taskId, number)

    /** The one queued or being collected, if any. */
    fun active(taskId: UUID): SourceSnapshot? = snapshots.findFirstByTaskIdAndStatusIn(taskId, SnapshotStatus.ACTIVE)

    fun detail(snapshot: SourceSnapshot): SnapshotDetail =
        SnapshotDetail(SnapshotSummary.of(snapshot), items.findBySnapshotIdOrderByCreatedAt(snapshot.id!!).map { SourceItemView.of(it) })

    /** The file at [path] in snapshot [number] of [task]; null for no such snapshot, no such file, or a path outside it. */
    fun file(
        task: DeliveryTask,
        number: Int,
        path: String,
    ): Path? {
        snapshot(task.id ?: return null, number) ?: return null
        return folder.resolve(folder.of(task.issueKey, number), path)
    }
}
