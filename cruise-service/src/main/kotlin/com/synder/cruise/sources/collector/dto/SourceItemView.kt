package com.synder.cruise.sources.collector.dto

import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import java.time.Instant

data class SourceItemView(
    val sourceId: String,
    val kind: SourceItemKind,
    val title: String?,
    val ref: String?,
    val path: String?,
    val revision: String?,
    val status: SourceItemStatus,
    val reason: String,
    val problem: String?,
    val loadedBy: String,
    val sizeBytes: Long?,
    val at: Instant?,
) {
    companion object {
        fun of(item: SourceItem) =
            SourceItemView(
                sourceId = item.sourceId,
                kind = item.kind,
                title = item.title,
                ref = item.ref,
                path = item.path,
                revision = item.revision,
                status = item.status,
                reason = item.reason,
                problem = item.problem,
                loadedBy = item.loadedBy,
                sizeBytes = item.sizeBytes,
                at = item.createdAt,
            )
    }
}
