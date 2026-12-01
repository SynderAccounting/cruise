package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Detects hung phases (no session output for longer than [DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS]) and restarts
 * them via [DeliveryService.continuePhase], which force-kills the stuck process and re-runs the phase keeping committed
 * work. Restarts are capped per phase by [DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS]; past the cap the phase is
 * marked [PhaseStatus.FAILED]. The counter resets when a phase advances ([DeliveryService.advancePhase]).
 *
 * A hung side session (PR comment round, CI fix, review summary, merge, QA rework) is aborted instead and the task gets
 * back the status the session borrowed ([SideSessionRecovery]); outside QA that costs one of the phase's restarts.
 *
 * A restart is slow, so each RUNNING task is loaded when its turn comes, and every write goes through
 * [DeliveryTaskWriter] onto the task as it is then, only while it is still the RUNNING phase the decision was about.
 */
@Service
class DeliveryPhaseWatchdogService(
    private val taskRepository: DeliveryTaskRepository,
    private val deliveryService: DeliveryService,
    private val settingsResolver: DeliverySettingsResolver,
    private val agentSessionManager: AgentSessionManager,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val phaseStarts: PhaseStarts,
    private val sideSessions: SideSessionRecovery,
) {
    fun checkHungPhases() {
        if (!settingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)) return
        val idleTimeoutMs = settingsResolver.getLong(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, 1_200_000L)
        val maxRestarts = settingsResolver.getInt(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, 3)
        // Below a minute is a mistake: 0, written straight to the database, would fail every start being prepared.
        val maxPrepare =
            Duration.ofMinutes(
                settingsResolver
                    .getLong(DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES, DEFAULT_MAX_PREPARE_MINUTES)
                    .takeIf { it >= 1 } ?: DEFAULT_MAX_PREPARE_MINUTES,
            )

        for (id in taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)) {
            // An externally claimed execution has no local session to be idle: its lease is the watchdog (sweepExpiredLeases).
            if (externalAgentDispatchService.hasActiveExternal(id)) continue
            // A start being prepared has no session yet to be silent (Jira, git and documents can take minutes), but not
            // forever: a worker blocked in Jira, a fetch or a repository lock holds the task's place and a slot. Past the
            // longest preparation allowed it is failed.
            val start = phaseStarts.startOf(id)
            if (start != null) {
                val preparing = Duration.between(start.acceptedAt, Instant.now())
                if (preparing > maxPrepare) failStalledStart(id, start, preparing.toMinutes())
                continue
            }
            val task = taskRepository.findById(id).orElse(null) ?: continue
            if (task.phaseStatus != PhaseStatus.RUNNING) continue
            // A start marker nothing is preparing is a start the portal lost: there is no session to continue. It gets the
            // idle timeout (a start accepted just now is young), then fails for a person to start again.
            val marker = task.startRequestedAt
            if (marker != null) {
                val ageMs = Duration.between(marker, Instant.now()).toMillis()
                if (ageMs > idleTimeoutMs) failLostStart(id, task.phase, marker, ageMs / 60_000)
                continue
            }
            val lastProgress =
                task.lastActivityAt
                    ?: task.phaseTimings.find { it.phase == task.phase }?.startedAt
                    ?: task.startedAt
                    ?: continue
            val idleMs = Duration.between(lastProgress, Instant.now()).toMillis()
            if (idleMs <= idleTimeoutMs) continue
            val idleMin = idleMs / 60_000
            val phase = task.phase

            // A side session is not the phase's work: a hung one is aborted and gives back the borrowed status. Restarting
            // the phase would rerun its own work (REVIEW's opening session for a silent comment round).
            val loss = sideSessions.lostSideSession(task)
            if (loss != null) {
                recoverSideSession(id, task, loss, idleMin, maxRestarts)
                continue
            }

            if (task.watchdogRestarts >= maxRestarts) {
                failTask(
                    id,
                    phase,
                    "watchdog: still hung after ${task.watchdogRestarts} restart(s) (idle $idleMin min) — giving up; use Retry & continue",
                )
                continue
            }

            // A restart the local-session gate would refuse (paused subscription, archived project) is not tried and
            // spends no restart: the phase fails with the reason.
            deliveryService.localStartRefusal(task)?.let { refusal ->
                failTask(id, phase, "watchdog: no output for $idleMin min, and it is not restarted: $refusal — use Retry & continue once it may run")
                continue
            }

            // Counted and stored before the restart, so the attempt counts however it ends — unless no slot was free for it.
            val attempt =
                taskWriter.update(id) { fresh ->
                    if (stillRunning(fresh, phase)) ++fresh.watchdogRestarts else null
                } ?: continue
            taskLog.append(id, "\n--- watchdog: no output for $idleMin min — restarting phase (attempt $attempt/$maxRestarts) ---\n")
            try {
                deliveryService.continuePhase(id)
                logger.info { "watchdog: restarted hung phase $phase for ${task.issueKey} (idle $idleMin min)" }
            } catch (e: StartRefusedForNow) {
                // Somebody's start was accepted since, or a delete or full rework is tearing the task down: it is theirs now.
                logger.info { "watchdog: ${task.issueKey} — ${e.message} Left to that start." }
            } catch (e: NoFreeSessionSlot) {
                // Refused before it wrote anything, for want of a slot, which is not the phase's failure: the attempt is given
                // back, and the phase fails with the reason, as one the gate refuses.
                giveBackRestart(id, phase, attempt)
                failTask(id, phase, "watchdog: restart refused, not counted: ${e.reason} — use Retry & continue once a slot is free")
            } catch (e: Exception) {
                failTask(id, phase, "watchdog: restart failed: ${e.message} — use Retry & continue")
            }
        }
    }

    /**
     * Aborts [task]'s hung side session and gives back the status it borrowed. Outside QA it costs one of the phase's
     * restarts, since the review monitor restarts a comment round while comments stand and a round that always hangs
     * would return forever; with the budget spent the task fails. The QA phases have no such budget.
     */
    private fun recoverSideSession(
        id: UUID,
        task: DeliveryTask,
        loss: SideSessionLoss,
        idleMin: Long,
        maxRestarts: Int,
    ) {
        val counted = !task.phase.isQaPhase
        agentSessionManager.abortSession(id)
        if (counted && task.watchdogRestarts >= maxRestarts) {
            // The same guarded write as a put-back, ending in FAILED: a task taken meanwhile or ended by the session stays.
            val line =
                "\n--- watchdog: ${loss.what} was silent for $idleMin min, and this phase's $maxRestarts restart(s) are spent - " +
                    "aborted, giving up; use Retry & continue ---\n"
            if (sideSessions.putBack(id, task.phase, loss.copy(returnTo = PhaseStatus.FAILED), line)) {
                logger.warn { "watchdog: marked ${task.issueKey} FAILED - its side sessions keep hanging" }
            }
            return
        }
        val budget = if (counted) " (restart ${task.watchdogRestarts + 1}/$maxRestarts of this phase)" else ""
        val line = "\n--- watchdog: ${loss.what} was silent for $idleMin min - aborted; the task is ${loss.returnTo} again$budget ---\n"
        val recovered = sideSessions.putBack(id, task.phase, loss, line) { fresh -> if (counted) fresh.watchdogRestarts++ }
        if (recovered) {
            logger.info { "watchdog: aborted a hung side session of ${task.issueKey} (${task.phase}, idle $idleMin min) - back to ${loss.returnTo}" }
        }
    }

    /**
     * Fails a task whose start [marker] has no worker behind it, on the task as it is now and only while that marker is
     * still the one judged, in [phase], RUNNING, with no session on it: a start accepted since stands, a live session is
     * the phase's work.
     */
    private fun failLostStart(
        id: UUID,
        phase: DeliveryPhase,
        marker: Instant,
        ageMin: Long,
    ) {
        val failed =
            taskWriter.update(id) { fresh ->
                if (fresh.phase != phase || fresh.phaseStatus != PhaseStatus.RUNNING || fresh.startRequestedAt != marker) return@update null
                if (agentSessionManager.isSessionActive(id)) return@update null
                fresh.phaseStatus = PhaseStatus.FAILED
                fresh.startRequestedAt = null
                fresh
            } ?: return
        // The start kept its request (DeliveryTask.startRequest): Retry & continue sends it again, a Start would not.
        val reason =
            "watchdog: the start accepted $ageMin min ago never reached its session, and nothing is preparing it; " +
                "Retry & continue sends it again"
        taskLog.append(id, "\n--- $reason ---\n")
        logger.warn { "watchdog: marked ${failed.issueKey} FAILED — $reason" }
    }

    /**
     * Gives up on [start], still being prepared (or cancelled and winding down) [minutes] after acceptance: cancelled so
     * it never launches, its slot and task place freed at once ([PhaseStarts.expire]), the task FAILED with the reason.
     * Only while the task is RUNNING with this start's marker; a start whose session launched meanwhile is left alone.
     */
    private fun failStalledStart(
        id: UUID,
        start: PhaseStart,
        minutes: Long,
    ) {
        val reason = "start failed: still preparing after $minutes min"
        if (!phaseStarts.expire(start, reason)) return
        val failed =
            taskWriter.update(id) { fresh ->
                if (fresh.phaseStatus != PhaseStatus.RUNNING || fresh.startRequestedAt != start.acceptedAt) return@update null
                fresh.phaseStatus = PhaseStatus.FAILED
                fresh.startRequestedAt = null
                fresh
            } ?: return
        taskLog.append(id, "\n--- $reason ---\n")
        logger.warn { "watchdog: marked ${failed.issueKey} FAILED — $reason" }
    }

    companion object {
        const val DEFAULT_MAX_PREPARE_MINUTES = 30L
    }

    private fun stillRunning(
        task: DeliveryTask,
        phase: DeliveryPhase,
    ): Boolean = task.phaseStatus == PhaseStatus.RUNNING && task.phase == phase

    /** Takes back restart [attempt] of [phase], on the task as it is now and only while that is still its count. */
    private fun giveBackRestart(
        id: UUID,
        phase: DeliveryPhase,
        attempt: Int,
    ) {
        taskWriter.update(id) { fresh ->
            if (fresh.phase == phase && fresh.watchdogRestarts == attempt) fresh.watchdogRestarts = attempt - 1
        }
    }

    /**
     * Marks the task FAILED with [reason] in the log and closes the phase's clock, on the task as it is now and only
     * while it is in [phase]. A start being prepared is cancelled first, under its lock, so nothing launches into a
     * given-up task. Then the hung session is aborted without its own ending, since left alive it would hold its slot
     * and write onto a given-up task; this happens only after the task was failed in [phase], so a run somebody
     * started meanwhile is not killed.
     */
    private fun failTask(
        id: UUID,
        phase: DeliveryPhase,
        reason: String,
    ) {
        phaseStarts.cancel(id, reason)
        val failed =
            taskWriter.update(id) { fresh ->
                if (fresh.phase != phase) return@update null
                fresh.phaseStatus = PhaseStatus.FAILED
                fresh.startRequestedAt = null
                fresh.phaseTimings.find { it.phase == fresh.phase }?.let { if (it.completedAt == null) it.completedAt = Instant.now() }
                fresh
            } ?: return
        agentSessionManager.abortSession(id)
        taskLog.append(id, "\n--- $reason ---\n")
        logger.warn { "watchdog: marked ${failed.issueKey} FAILED — $reason" }
    }
}
