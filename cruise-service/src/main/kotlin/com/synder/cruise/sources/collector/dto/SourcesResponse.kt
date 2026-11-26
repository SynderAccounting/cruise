package com.synder.cruise.sources.collector.dto

import com.synder.cruise.sources.collector.SourceKind

/**
 * What the Sources tab shows: whether the collector runs, a task's snapshots newest first, the newest one in full, and the
 * kinds of source a person may ask the newest finished one for.
 */
data class SourcesResponse(
    val collector: CollectorState,
    val snapshots: List<SnapshotSummary>,
    val current: SnapshotDetail?,
    val kinds: List<SourceKind> = emptyList(),
    /** Whether the task's phases read its snapshot besides the Jira excerpt. */
    val reading: PhaseReadingView? = null,
)
