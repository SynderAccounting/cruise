package com.synder.cruise.sources.collector.service

import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import java.time.Instant

/** A snapshot as an agent waiting on it sees it: its number, where its collection is, who asked, and why it failed. */
data class AgentSnapshotState(
    val snapshot: Int,
    val status: SnapshotStatus,
    val requestedBy: String,
    val queuedAt: Instant,
    val finishedAt: Instant?,
    val error: String?,
) {
    companion object {
        fun of(snapshot: SourceSnapshot) =
            AgentSnapshotState(snapshot.number, snapshot.status, snapshot.requestedBy, snapshot.queuedAt, snapshot.finishedAt, snapshot.error)
    }
}
