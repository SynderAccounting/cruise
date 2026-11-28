package com.synder.cruise.sources.collector.domain

/** What asked for a snapshot. */
enum class SnapshotTrigger {
    /** A phase of the task started, and the task had no snapshot. */
    PHASE_START,

    /** Somebody pressed Refresh on the task's Sources tab. */
    REFRESH,

    /** A full rework from the task's first phase: the task is read again from scratch. */
    FULL_REWORK,

    /** An external agent working on the task asked for a fresh one (`POST …/sources/…/refresh`). */
    AGENT,
}
