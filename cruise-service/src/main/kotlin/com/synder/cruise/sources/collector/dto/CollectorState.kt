package com.synder.cruise.sources.collector.dto

/** Whether the collector runs — and, when its setting cannot be used, why not. */
data class CollectorState(
    val enabled: Boolean,
    val collectOnPhaseStart: Boolean,
    val problem: String?,
)
