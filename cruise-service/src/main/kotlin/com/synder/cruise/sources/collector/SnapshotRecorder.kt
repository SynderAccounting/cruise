package com.synder.cruise.sources.collector

import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import java.util.UUID

/**
 * What one collection took, written as it happens — an item reaches the database the moment it is loaded or given up,
 * so a collection the portal loses half-way still says what it had. Also the notes on what could not be read, which
 * ticket.md opens with. Not a bean: one per collection.
 */
class SnapshotRecorder(
    private val snapshotId: UUID,
    private val items: SourceItemRepository,
    /** Who loads: the collector, or the run that asked — `RESEARCH #1`. */
    private val loadedBy: String = COLLECTOR,
    /** The run that asked, for an item a request loads. */
    private val executionId: UUID? = null,
) {
    private val recorded = mutableListOf<SourceItem>()
    private val seen = mutableSetOf<String>()

    /** Parts that could not be read — what ticket.md lists under "What could not be loaded". */
    val notes = mutableListOf<String>()

    val all: List<SourceItem> get() = recorded.toList()

    /** Something wanted was not loaded, or a part could not be read: the snapshot is PARTIAL. */
    val partial: Boolean get() = notes.isNotEmpty() || recorded.any { it.status == SourceItemStatus.NOT_LOADED }

    fun known(sourceId: String): Boolean = sourceId in seen

    fun loaded(
        sourceId: String,
        kind: SourceItemKind,
        title: String?,
        ref: String?,
        path: String?,
        reason: String,
        revision: String? = null,
        sizeBytes: Long? = null,
    ): SourceItem? =
        record(
            SourceItem(
                snapshotId = snapshotId,
                sourceId = sourceId,
                kind = kind,
                title = title,
                ref = ref,
                path = path,
                revision = revision,
                status = SourceItemStatus.LOADED,
                reason = reason,
                loadedBy = loadedBy,
                sizeBytes = sizeBytes,
                executionId = executionId,
            ),
        )

    fun notLoaded(
        sourceId: String,
        kind: SourceItemKind,
        title: String?,
        ref: String?,
        reason: String,
        problem: String,
    ): SourceItem? =
        record(
            SourceItem(
                snapshotId = snapshotId,
                sourceId = sourceId,
                kind = kind,
                title = title,
                ref = ref,
                status = SourceItemStatus.NOT_LOADED,
                reason = reason,
                problem = problem,
                loadedBy = loadedBy,
                executionId = executionId,
            ),
        )

    fun note(text: String) {
        notes += text
    }

    /** One item per source: a source met twice — linked from the description and a comment — is the first one. */
    private fun record(item: SourceItem): SourceItem? {
        if (!seen.add(item.sourceId)) return null
        return items.save(item).also { recorded += it }
    }

    companion object {
        /** Who loads an item the collection takes by itself; a source a phase asks for later names the phase. */
        const val COLLECTOR = "collector"
    }
}
