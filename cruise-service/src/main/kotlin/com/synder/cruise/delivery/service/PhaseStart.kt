package com.synder.cruise.delivery.service

import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One start being prepared: its task's place in [PhaseStarts], its session slot, and whether it was cancelled. */
class PhaseStart internal constructor(
    val taskId: UUID,
    val issueKey: String,
    /**
     * When the start was accepted: the task's start marker ([com.synder.cruise.delivery.domain.DeliveryTask.startRequestedAt])
     * while the start owns the task, which its worker compares before writing anything. To the microsecond the database
     * keeps, and never the same for two starts ([PhaseStarts.begin]).
     */
    val acceptedAt: Instant,
) {
    internal lateinit var slot: SlotReservation

    internal val holdsSlot: Boolean get() = this::slot.isInitialized

    private val lock = ReentrantLock()

    internal val finished = CountDownLatch(1)

    @Volatile private var cancelledBecause: String? = null

    /** Whether its session runs: the start is over then, though its worker may not have returned. */
    @Volatile internal var launched = false
        private set

    /** Whether its place and slot were given back before its worker returned ([PhaseStarts.expire]). */
    @Volatile internal var expired = false

    val cancellation: String? get() = cancelledBecause

    /**
     * Records that the session runs, under the start lock right after the launch. The start then stops holding the
     * task's place ([PhaseStarts.begin]): the session's end begins the task's next start, which must not find this one
     * in the way while its worker returns.
     */
    fun markLaunched() {
        launched = true
    }

    fun ensureWanted() {
        cancelledBecause?.let { throw StartCancelled(it) }
    }

    /**
     * Runs [block] under the start lock (the worker's last check and its launch). [PhaseStarts.cancel] takes the same
     * lock, so a cancel lands either before the check and nothing launches, or after the launch and stops its session.
     */
    fun <T> underLock(block: () -> T): T = lock.withLock(block)

    internal fun cancel(reason: String) =
        lock.withLock {
            if (cancelledBecause == null) cancelledBecause = reason
        }

    /** [cancel], unless the session has launched; true when the start is cancelled now and will never launch. */
    internal fun cancelUnlessLaunched(reason: String): Boolean =
        lock.withLock {
            if (launched) return@withLock false
            if (cancelledBecause == null) cancelledBecause = reason
            true
        }
}
