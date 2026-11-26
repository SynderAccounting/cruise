package com.synder.cruise.sources.collector.service

import com.synder.cruise.sources.collector.SourceKind

/** How many sources this run has asked for, of how many it may — and the kinds it may ask for, with what each `ref` is. */
data class AgentRequestBudget(
    val used: Long,
    val budget: Int,
    val kinds: List<SourceKind> = emptyList(),
)
