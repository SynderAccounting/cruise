package com.synder.cruise.sources.collector.repository

import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface SourceItemRepository : JpaRepository<SourceItem, UUID> {
    /** What the snapshot holds and wanted, in the order the collection met it. */
    fun findBySnapshotIdOrderByCreatedAt(snapshotId: UUID): List<SourceItem>

    fun findBySnapshotIdAndSourceId(
        snapshotId: UUID,
        sourceId: String,
    ): SourceItem?

    /** How many sources [executionId] has asked for in the snapshot — what its budget is measured against. */
    fun countBySnapshotIdAndExecutionId(
        snapshotId: UUID,
        executionId: UUID,
    ): Long

    /** How many sources of [kind] [executionId] has asked for — what a kind with a cap of its own is measured against. */
    fun countBySnapshotIdAndExecutionIdAndKind(
        snapshotId: UUID,
        executionId: UUID,
        kind: SourceItemKind,
    ): Long
}
