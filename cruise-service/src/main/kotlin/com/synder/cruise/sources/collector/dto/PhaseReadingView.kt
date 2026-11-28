package com.synder.cruise.sources.collector.dto

/**
 * `sources.phases` as the Sources tab shows it: [mode] off, per-task or all; [chosen] whether this task is switched on —
 * what counts in per-task; [reads] whether its phases read the snapshot now; [waitSeconds] how long a phase start waits
 * for one being collected.
 */
data class PhaseReadingView(
    val mode: String,
    val chosen: Boolean,
    val reads: Boolean,
    val waitSeconds: Int,
)
