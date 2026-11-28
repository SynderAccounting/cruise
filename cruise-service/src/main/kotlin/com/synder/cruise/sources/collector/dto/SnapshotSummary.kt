package com.synder.cruise.sources.collector.dto

import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import java.time.Instant

data class SnapshotSummary(
    val number: Int,
    val status: SnapshotStatus,
    val trigger: SnapshotTrigger,
    val requestedBy: String,
    val queuedAt: Instant,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val jiraUpdatedAt: Instant?,
    val staleSince: Instant?,
    val error: String?,
) {
    companion object {
        fun of(snapshot: SourceSnapshot) =
            SnapshotSummary(
                number = snapshot.number,
                status = snapshot.status,
                trigger = snapshot.trigger,
                requestedBy = snapshot.requestedBy,
                queuedAt = snapshot.queuedAt,
                startedAt = snapshot.startedAt,
                finishedAt = snapshot.finishedAt,
                jiraUpdatedAt = snapshot.jiraUpdatedAt,
                staleSince = snapshot.staleSince,
                error = snapshot.error,
            )
    }
}
