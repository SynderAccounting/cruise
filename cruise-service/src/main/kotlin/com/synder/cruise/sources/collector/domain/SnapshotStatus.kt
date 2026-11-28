package com.synder.cruise.sources.collector.domain

/** Where a snapshot is: waiting, being collected, or how its collection ended. */
enum class SnapshotStatus {
    /** Asked for; waiting for a collector thread. */
    QUEUED,

    /** A collector thread is taking the sources now. */
    COLLECTING,

    /** Everything it wanted is in it. */
    READY,

    /** The ticket is in it, and something it wanted is not — each named on its item, with what went wrong. */
    PARTIAL,

    /** The issue itself could not be read: there is no ticket.md, and [SourceSnapshot.error] says why. */
    FAILED,
    ;

    val active: Boolean get() = this in ACTIVE

    companion object {
        /** The states the database lets a task hold one snapshot in at most. */
        val ACTIVE: Set<SnapshotStatus> = setOf(QUEUED, COLLECTING)

        /** A collection that ended with the ticket in it: what a reader is given. */
        val FINISHED: Set<SnapshotStatus> = setOf(READY, PARTIAL)
    }
}
