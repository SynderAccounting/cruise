package com.synder.cruise.sources.collector

import com.synder.cruise.sources.collector.domain.SnapshotStatus
import java.time.Instant

/** How a collection ended: what the snapshot becomes. */
data class CollectionOutcome(
    val status: SnapshotStatus,
    val error: String?,
    val jiraUpdatedAt: Instant?,
)
