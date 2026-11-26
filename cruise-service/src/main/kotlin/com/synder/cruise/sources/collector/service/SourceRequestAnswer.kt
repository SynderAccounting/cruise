package com.synder.cruise.sources.collector.service

/** Where a request stands: `LOADED` with the item when the snapshot already has it, `QUEUED` while the collector loads it. */
data class SourceRequestAnswer(
    val id: String,
    val status: String,
    val item: AgentSourceItem? = null,
)
