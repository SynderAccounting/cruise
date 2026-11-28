package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus

/**
 * One pass's writes to one task. [task] is the copy the pass works on and is never saved. Each [write] puts what the
 * pass changed among [REVIEW_MONITOR_FIELDS] onto the task as it is now, and runs the pass's decision on that fresh copy
 * in the same short transaction.
 */
internal class MonitorWrites(
    private val writer: DeliveryTaskWriter,
    private val task: DeliveryTask,
) {
    private var since = REVIEW_MONITOR_FIELDS.capture(task)

    /**
     * The phase status as the pass found the task, before anything the pass started set it RUNNING. Decides for the
     * whole pass whether it may start work on the task or move it.
     */
    val found: PhaseStatus = task.phaseStatus

    /** Writes the pass's changes, then runs [decide] on the fresh copy; null when the task is gone. */
    fun <T> write(decide: (DeliveryTask) -> T): T? {
        val answer =
            writer.update(task.id!!) { fresh ->
                since.applyChanges(task, fresh)
                decide(fresh)
            }
        since = REVIEW_MONITOR_FIELDS.capture(task)
        return answer
    }

    fun flush() {
        if (since.anyChangeIn(task)) write { }
    }
}
