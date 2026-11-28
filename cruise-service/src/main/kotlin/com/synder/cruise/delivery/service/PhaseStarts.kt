package com.synder.cruise.delivery.service

import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/**
 * The phase starts accepted but not launched yet, at most one per task, and the hand-over of each to the pool that
 * prepares it.
 *
 * A start is accepted on the caller's thread and answered at once; the slow part (Jira, git, documents, launch) runs on
 * [runner]. From [begin] to the end of that work the start holds its task's place, which refuses a second start of the
 * task, and a session slot ([AgentSessionManager.reserveSlot]), which makes the concurrency limit hold for starts still
 * being prepared. Both are given back however the work ends, or when the start never reaches the pool ([abandon], a
 * rolled-back transaction).
 *
 * Whoever stops, fails, deletes or restarts a task cancels its start first ([cancel]) under the start's lock; the worker
 * checks between steps and once more, under that lock, right before launching. A cancelled start does not refuse the
 * task's next start, and one the idle watchdog gives up on ([expire]) gives its slot back at once, since its worker may
 * be blocked where no check reaches it. A teardown still waits for such workers ([cancelAndWait]), and a worker writes
 * nothing onto the task once a later start or a decision replaced its marker. While a delete or full rework tears a task
 * down ([closing]), no start of it begins.
 */
@Component
class PhaseStarts(
    private val sessions: AgentSessionManager,
    private val runner: PhaseStartRunner,
) {
    private val starts = ConcurrentHashMap<UUID, PhaseStart>()

    private val atWork: MutableSet<PhaseStart> = ConcurrentHashMap.newKeySet()

    /** The tasks being torn down, with how many teardowns of each are under way. Guarded by [places]. */
    private val tornDown = HashMap<UUID, Int>()

    /** Taken around a teardown's mark and a start's place, so either the start is refused or the teardown cancels it. */
    private val places = Any()

    private val lastAccepted = AtomicReference<Instant?>(null)

    internal var cancelWait: Duration = Duration.ofSeconds(30)

    internal var clock: () -> Instant = { Instant.now() }

    val shuttingDown: Boolean get() = runner.shuttingDown

    /**
     * Takes [taskId]'s place and a session slot for its start, or refuses having taken neither and written nothing:
     * [StartAlreadyBeingPrepared], [TaskBeingTornDown] ([closing]), or [NoFreeSessionSlot]. A start whose session runs
     * ([PhaseStart.markLaunched]) or that was cancelled gives its place up.
     */
    fun begin(
        taskId: UUID,
        issueKey: String,
    ): PhaseStart {
        val start = PhaseStart(taskId, issueKey, nextAcceptTime())
        synchronized(places) {
            if (taskId in tornDown) throw TaskBeingTornDown(issueKey)
            if (!takePlace(taskId, start)) throw StartAlreadyBeingPrepared(issueKey)
        }
        atWork += start
        try {
            start.slot = sessions.reserveSlot(taskId)
        } catch (e: Exception) {
            finish(start)
            throw e
        }
        return start
    }

    /**
     * Hands [start] to the pool to run [work], at once or, inside a transaction, once it commits: the work reads the
     * task fresh and must find what the caller wrote. A rolled-back transaction gives the start up instead.
     *
     * A pool that will not take the work (any throw) gives the start up too and [onRefused] hears why: the caller wrote
     * the task as being prepared and nothing else would end it. After a commit it is told on a thread of its own, since
     * a write from a transaction's completion joins the ended transaction and is lost (`ReviewHandoffAfterCommitTest`).
     */
    fun handOff(
        start: PhaseStart,
        onRefused: (Exception) -> Unit = {},
        work: () -> Unit,
    ) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            submit(start, work, onRefused)
            return
        }
        // Captured here, not read at completion: a commit callback runs on whatever thread finishes the transaction,
        // which carries no project, or somebody else's.
        val tenant = TenantContext.snapshot()
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) {
                        finish(start)
                        return
                    }
                    TenantContext.runAs(tenant) {
                        submit(start, work) { e ->
                            Thread(TenantContext.wrap { onRefused(e) }, "phase-start-refused").apply { isDaemon = true }.start()
                        }
                    }
                }
            },
        )
    }

    fun abandon(start: PhaseStart) = finish(start)

    /** The start holding [taskId]'s place whose session has not launched (prepared, or cancelled and winding down); null if none. */
    fun startOf(taskId: UUID): PhaseStart? = starts[taskId]?.takeIf { !it.launched }

    fun isPreparing(taskId: UUID): Boolean = startOf(taskId)?.let { it.cancellation == null } == true

    fun holdsPlace(start: PhaseStart): Boolean = starts[start.taskId] === start

    /**
     * Cancels the start of [taskId] being prepared, if any, under its lock: a worker past its last check has launched by
     * the time this returns, one before it will not launch. Returns whether there was one.
     */
    fun cancel(
        taskId: UUID,
        reason: String,
    ): Boolean {
        val start = starts[taskId] ?: return false
        start.cancel(reason)
        return true
    }

    /**
     * Gives up on [start] for good: cancelled, its slot and task place given back at once rather than when its worker
     * returns, which may be never if blocked in Jira, a fetch or a repository lock. The idle watchdog's answer to a
     * preparation past the longest allowed. False, with nothing changed, once its session has launched.
     */
    fun expire(
        start: PhaseStart,
        reason: String,
    ): Boolean {
        if (!start.cancelUnlessLaunched(reason)) return false
        start.expired = true
        release(start)
        runner.stranded(stranded())
        logger.warn { "${start.issueKey}: the start accepted at ${start.acceptedAt} was given up on — $reason" }
        return true
    }

    /**
     * Runs [teardown] (a delete, a full rework) with [taskId] marked as torn down: [begin] refuses the task until it is
     * over, so a start accepted meanwhile cannot prepare the worktrees being removed. Inside a transaction the mark
     * stays until it completes, since until then the teardown's writes are not what others read. A start that took its
     * place before the mark is the caller's to cancel ([cancelAndWait]).
     */
    fun <T> closing(
        taskId: UUID,
        teardown: () -> T,
    ): T {
        synchronized(places) { tornDown.merge(taskId, 1, Int::plus) }
        val untilCompletion = TransactionSynchronizationManager.isSynchronizationActive()
        if (untilCompletion) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCompletion(status: Int) = open(taskId)
                },
            )
        }
        try {
            return teardown()
        } finally {
            if (!untilCompletion) open(taskId)
        }
    }

    private fun open(taskId: UUID) {
        synchronized(places) {
            tornDown.computeIfPresent(taskId) { _, count -> (count - 1).takeIf { it > 0 } }
        }
    }

    /**
     * [cancel], then up to [cancelWait] for every worker of the task's starts to finish, for a caller about to tear down
     * worktrees a worker may be preparing. This includes starts cancelled before (Stop, idle watchdog). A worker stops
     * at its next check, once its git command returns. If one is still at work after the wait nothing may be torn down
     * and this refuses: [StillPreparingAStart] for the start this cancelled, else [CancelledStartWindingDown].
     */
    fun cancelAndWait(
        taskId: UUID,
        reason: String,
    ) {
        val current = starts[taskId]
        val cancelledBefore = current?.cancellation != null
        cancel(taskId, reason)
        val deadline = System.nanoTime() + cancelWait.toNanos()
        val left =
            atWork
                .filter {
                    it.taskId == taskId
                }.filterNot { it.finished.await((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS) }
        if (left.isEmpty()) return
        val issueKey = left.first().issueKey
        throw if (current != null && current in left && !cancelledBefore) StillPreparingAStart(issueKey) else CancelledStartWindingDown(issueKey)
    }

    /** Waits up to [timeout] for the task's start to be over; true when none is being prepared any more. */
    fun awaitFinished(
        taskId: UUID,
        timeout: Duration,
    ): Boolean {
        val start = starts[taskId] ?: return true
        return start.finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS)
    }

    private fun submit(
        start: PhaseStart,
        work: () -> Unit,
        onRefused: (Exception) -> Unit,
    ) {
        try {
            runner.submit {
                try {
                    work()
                } catch (e: Exception) {
                    logger.error(e) { "${start.issueKey}: preparing the start failed outside its own handling" }
                } finally {
                    finish(start)
                }
            }
        } catch (e: Exception) {
            logger.warn { "${start.issueKey}: the start could not be handed to the pool (${e.message}) — given up" }
            finish(start)
            try {
                onRefused(e)
            } catch (failure: Exception) {
                logger.error(failure) { "${start.issueKey}: the start the pool refused could not be reported on the task" }
            }
        }
    }

    /** Puts [start] in [taskId]'s place, over a launched or cancelled start; false when one is still being prepared. */
    private fun takePlace(
        taskId: UUID,
        start: PhaseStart,
    ): Boolean {
        while (true) {
            val existing = starts.putIfAbsent(taskId, start) ?: return true
            if (!existing.launched && existing.cancellation == null) return false
            if (starts.replace(taskId, existing, start)) return true
            // The existing start's worker gave the place up meanwhile: take it afresh.
        }
    }

    /** An accept time to the microsecond, later than any handed out before, even if the clock stands still or steps back. */
    private fun nextAcceptTime(): Instant =
        lastAccepted.updateAndGet { last ->
            val now = clock().truncatedTo(ChronoUnit.MICROS)
            if (last != null && !now.isAfter(last)) last.plus(1, ChronoUnit.MICROS) else now
        }!!

    /** Gives the slot and the task's place back, the slot first so a following start of the task finds it free. */
    private fun release(start: PhaseStart) {
        if (start.holdsSlot) sessions.releaseSlot(start.slot)
        starts.remove(start.taskId, start)
    }

    /** The end of [start]'s work: what it holds is given back and whoever waits is told. */
    private fun finish(start: PhaseStart) {
        if (!start.expired) release(start)
        atWork.remove(start)
        start.finished.countDown()
        if (start.expired) runner.stranded(stranded())
    }

    private fun stranded(): Int = atWork.count { it.expired }
}
