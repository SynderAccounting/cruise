package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The one owner of a phase's clock: the `delivery_phase_timings` row the card's phase strip reads for "09:14 → 09:52"
 * and a duration. Both local and external executors stamp through it, so a phase handed to an external agent, which
 * opens no session here, still gets its row.
 *
 * Two shapes of the same pair: the id-based methods load and save the task themselves, for callers holding only an id
 * (a session callback on its own thread); the instance-based ones mutate the task a write is holding (the copy
 * [DeliveryTaskWriter.update] loaded), mid-way through the caller's own edits where a second load would fight them.
 * Never stamp a copy loaded before the write: nobody saves it and the stamp is lost.
 *
 * A QA phase's clock is not stamped here. QA runs no session: Start QA starts Preparation's clock ([QaDeployService]),
 * entering Testing or Test result starts theirs, and approving closes each ([DeliveryService]). A QA rework, CI fix or
 * base merge is not the phase's work and must not stamp Preparation, whose start says testing has begun (it would hide
 * Start QA and get the QA agent's deploy refused).
 */
@Component
class PhaseTimeline(
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
) {
    /**
     * Stamps the start of [task]'s current phase, clearing any finish (a retry restarts the clock). The activity stamp
     * moves in every phase, since the idle watchdog measures silence from it, and is written at once through [TaskLog].
     */
    fun stampStarted(task: DeliveryTask) {
        val now = Instant.now()
        taskLog.touch(task, now)
        if (task.phase.isQaPhase) return
        val existing = task.phaseTimings.find { it.phase == task.phase }
        if (existing != null) {
            existing.startedAt = now
            existing.completedAt = null
        } else {
            task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = task.phase, startedAt = now))
        }
    }

    /** Stamps the finish of [task]'s current phase unless it has one; a phase with no row is left alone (no duration from nothing). */
    fun stampCompleted(task: DeliveryTask) {
        if (task.phase.isQaPhase) return
        task.phaseTimings.find { it.phase == task.phase }?.let {
            if (it.completedAt == null) it.completedAt = Instant.now()
        }
    }

    fun markStarted(taskId: UUID) = onTask(taskId, "started", ::stampStarted)

    fun markCompleted(taskId: UUID) = onTask(taskId, "completed", ::stampCompleted)

    /** A clock is never worth failing a run over: a stamp that cannot be written is logged and dropped. */
    private fun onTask(
        taskId: UUID,
        what: String,
        stamp: (DeliveryTask) -> Unit,
    ) {
        try {
            taskWriter.update(taskId, stamp)
        } catch (e: Exception) {
            logger.warn { "Failed to mark phase $what for $taskId: ${e.message}" }
        }
    }
}
