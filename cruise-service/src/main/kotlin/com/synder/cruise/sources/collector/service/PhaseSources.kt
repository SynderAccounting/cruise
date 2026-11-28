package com.synder.cruise.sources.collector.service

/** What a phase about to start reads: a snapshot, or — [snapshot] null — the Jira excerpt; [note] says which and why, for the log. */
data class PhaseSources(
    val snapshot: PhaseSnapshot?,
    val note: String,
)
