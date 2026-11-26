package com.synder.cruise.sources.collector.dto

data class SnapshotDetail(
    val snapshot: SnapshotSummary,
    val items: List<SourceItemView>,
)
