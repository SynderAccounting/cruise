package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Recovers tasks orphaned by a server restart. At startup every [PhaseStatus.RUNNING] task is provably dead, since its
 * CLI subprocess did not survive and [AgentSessionManager.activeSessions] is empty.
 *
 * Each orphan is auto-resumed via [DeliveryService.continuePhase] (as the manual "Retry & continue": keeps committed
 * work, continueMode, skips pre-start hooks), up to [DeliverySettingKeys.MAX_CONCURRENT_SESSIONS] and the
 * organization's own limit ([OrganizationSessionLimits]); the pass runs as each project in turn. Orphans over either
 * limit, or whose resume throws, are marked [PhaseStatus.FAILED] with the reason in the log. Runs on
 * [ApplicationReadyEvent], before the queue-poll job's 45s initial delay, so it never contends with queued work.
 *
 * A task whose latest run was a side session (PR comment round, CI fix, review summary, merge, QA rework), and any task
 * left RUNNING in a QA phase, is not resumed: it gets back the status the session borrowed ([SideSessionRecovery]).
 *
 * The portal answers requests while the pass runs, so each orphan is loaded when its turn comes and every write goes
 * onto the task as it is then ([DeliveryTaskWriter]). A start being prepared ([PhaseStarts]) or a session started since
 * the boot is this run's and left alone; only a start marker older than the boot was lost by the restart.
 */
@Component
class DeliveryStartupReconciler(
    private val taskRepository: DeliveryTaskRepository,
    private val deliveryService: DeliveryService,
    private val agentSessionManager: AgentSessionManager,
    private val settingsResolver: DeliverySettingsResolver,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val phaseStarts: PhaseStarts,
    private val sideSessions: SideSessionRecovery,
) {
    /** When this run began, before any request: a start marker older than this was written by the previous run. Visible for tests. */
    internal var bootedAt: Instant = Instant.now()

    fun reconcileOnStartup() = reconcile()

    fun reconcile() {
        // Oldest first, so the limit guard is deterministic.
        val orphans = taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)
        if (orphans.isEmpty()) {
            logger.info { "startup-reconcile: no orphaned RUNNING phases" }
            return
        }
        logger.info { "startup-reconcile: found ${orphans.size} orphaned RUNNING task(s); recovering" }
        val max = settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)
        val maxResumes = settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)
        for (id in orphans) {
            // Called once per project by TenantStartup inside Tenancy.forEachActiveProject, which isolates one project's
            // failure from the rest. An orphan that cannot be judged stays as it is.
            try {
                reconcileOrphan(id, max, maxResumes)
            } catch (e: Exception) {
                logger.error(e) { "startup-reconcile: could not recover orphan $id — left as it is: ${e.message}" }
            }
        }
    }

    private fun reconcileOrphan(
        id: UUID,
        max: Int,
        maxResumes: Int,
    ) {
        val task = taskRepository.findById(id).orElse(null) ?: return
        if (task.phaseStatus != PhaseStatus.RUNNING) return
        // A phase handed to an external agent runs on another machine and outlives this restart; its lease watches it, and
        // resuming here would abandon its claim and queue the work twice.
        if (externalAgentDispatchService.hasActiveExternal(id)) {
            logger.info { "startup-reconcile: ${task.issueKey} (${task.phase}) is with an external agent — left alone" }
            return
        }
        // A start being prepared or a session started since the boot is this run's: resuming would kill that session and
        // failing the start would end a preparation under way.
        if (phaseStarts.startOf(id) != null || agentSessionManager.isBusy(id)) {
            logger.info { "startup-reconcile: ${task.issueKey} (${task.phase}) is being worked on since the boot — left alone" }
            return
        }
        // A start still being prepared when the portal went down ran nothing. Resuming in continue mode would drop what it
        // carried (a Request Changes text, the start hooks), so it fails and Retry & continue sends it again; only while
        // the marker is the one judged. A marker this run wrote is the idle watchdog's to fail.
        val marker = task.startRequestedAt
        if (marker != null) {
            if (marker.isBefore(bootedAt)) {
                markFailed(id, task.phase, RESTARTED_WHILE_PREPARING, onlyIf = { it.startRequestedAt == marker })
            } else {
                logger.info { "startup-reconcile: ${task.issueKey} (${task.phase}) has a start marker from this run — left to the watchdog" }
            }
            return
        }
        // A side session borrows the task's status while it runs. Lost with the restart, it gives the status back as its
        // own end would; continuing the phase would rerun its work and a QA phase, running no session, could only fail.
        // No slot is needed.
        val loss = sideSessions.lostSideSession(task)
        if (loss != null) {
            recoverSideSession(id, task, loss, maxResumes)
            return
        }
        // Crash-loop guard: a phase that keeps killing the process on resume (e.g. an OOM during its build) would be
        // resumed on every restart forever. After maxResumes attempts give up; reset the counter so a later manual
        // Retry & continue starts with a fresh budget.
        if (task.reconcileResumes >= maxResumes) {
            markFailed(
                id,
                task.phase,
                "Server kept restarting while this phase ran; auto-resumed $maxResumes× without finishing " +
                    "(likely out of memory during a build) — giving up. Fix the cause, then use Retry & continue.",
                resetResumes = true,
            )
            return
        }
        // A resume the local-session gate would refuse (paused subscription, archived project) is not tried and spends no
        // resume budget: the phase fails with the reason.
        deliveryService.localStartRefusal(task)?.let { refusal ->
            markFailed(id, task.phase, "Server restarted while RUNNING; not resumed: $refusal — use Retry & continue once it may run")
            return
        }
        if (agentSessionManager.getActiveSessionCount() >= max) {
            markFailed(id, task.phase, CONCURRENCY_LIMIT_REACHED)
            return
        }
        // The organization's own limit holds after a restart: what it resumed already fills it.
        if (agentSessionManager.organizationFull()) {
            markFailed(id, task.phase, ORGANIZATION_LIMIT_REACHED)
            return
        }
        // Stored BEFORE resuming: if the process dies again mid-resume the increment must already be on disk.
        val resumes =
            taskWriter.update(id) { fresh ->
                if (fresh.phaseStatus == PhaseStatus.RUNNING && fresh.phase == task.phase) ++fresh.reconcileResumes else null
            } ?: return
        try {
            deliveryService.continuePhase(id)
            logger.info { "startup-reconcile: auto-resumed ${task.issueKey} (${task.phase}) [resume $resumes/$maxResumes]" }
        } catch (e: StartRefusedForNow) {
            // Somebody started it again meanwhile, or is deleting or reworking it: the task is theirs.
            logger.info { "startup-reconcile: ${task.issueKey} — ${e.message} Left to that start." }
        } catch (e: NoFreeSessionSlot) {
            // The last slot went to another start since the checks above: refused before it wrote anything, so the resume is
            // given back, and the orphan fails as one beyond the limit does.
            giveBackResume(id, task.phase, resumes)
            markFailed(id, task.phase, if (e.organization) ORGANIZATION_LIMIT_REACHED else CONCURRENCY_LIMIT_REACHED)
        } catch (e: Exception) {
            markFailed(id, task.phase, "Server restarted while RUNNING; auto-resume failed: ${e.message} — use Retry & continue")
        }
    }

    /** Takes back resume [resumes] of [phase], on the task as it is now and only while that is still its count. */
    private fun giveBackResume(
        id: UUID,
        phase: DeliveryPhase,
        resumes: Int,
    ) {
        taskWriter.update(id) { fresh ->
            if (fresh.phase == phase && fresh.reconcileResumes == resumes) fresh.reconcileResumes = resumes - 1
        }
    }

    /**
     * Gives a lost side session's status back, unless it is the latest of sessions in a row that went down with the
     * portal: that would take it down each time it is started again, so past the resume budget the task fails. Losses
     * with a finished run between them (deploys landing during side sessions) are no such row and cost nothing.
     */
    private fun recoverSideSession(
        id: UUID,
        task: DeliveryTask,
        loss: SideSessionLoss,
        maxResumes: Int,
    ) {
        val lostInARow = sideSessions.lostToRestartsInARow(task, maxResumes + 1)
        if (lostInARow > maxResumes) {
            markFailed(
                id,
                task.phase,
                "Server kept restarting while ${loss.what} ran; lost $lostInARow× in a row (likely out of memory during a " +
                    "build) — giving up instead of having it started again. Fix the cause, then use Retry & continue.",
            )
            return
        }
        val line =
            "\n--- the portal restarted during ${loss.what}; it is not resumed, and the task is ${loss.returnTo} again, " +
                "as before that session. ${loss.startedAgainBy} ---\n"
        if (sideSessions.putBack(id, task.phase, loss, line)) {
            logger.info { "startup-reconcile: ${task.issueKey} (${task.phase}) lost a side session — back to ${loss.returnTo}" }
        }
    }

    /**
     * The normal FAILED close-out: status, reason in the log, current phase timing closed, a start marker cleared; on
     * the task as it is now, only while it is in [phase] and [onlyIf] holds. [resetResumes] gives a later Retry &
     * continue a fresh budget.
     */
    private fun markFailed(
        id: UUID,
        phase: DeliveryPhase,
        reason: String,
        resetResumes: Boolean = false,
        onlyIf: (DeliveryTask) -> Boolean = { true },
    ) {
        val failed =
            taskWriter.update(id) { fresh ->
                if (fresh.phase != phase || !onlyIf(fresh)) return@update null
                if (resetResumes) fresh.reconcileResumes = 0
                fresh.phaseStatus = PhaseStatus.FAILED
                fresh.startRequestedAt = null
                fresh.phaseTimings.find { it.phase == fresh.phase }?.let { timing ->
                    if (timing.completedAt == null) timing.completedAt = Instant.now()
                }
                fresh
            } ?: return
        taskLog.append(id, "\n--- $reason ---\n")
        logger.warn { "startup-reconcile: marked ${failed.issueKey} FAILED — $reason" }
    }

    companion object {
        /** The start never ran and kept its request ([DeliveryTask.startRequest]). */
        const val RESTARTED_WHILE_PREPARING = "the portal restarted while preparing the start; Retry & continue sends it again"

        /** An orphan no session slot of the server is left for. */
        const val CONCURRENCY_LIMIT_REACHED = "Server restarted while RUNNING; concurrency limit reached — use Retry & continue"

        /** An orphan over its organization's session limit fails as one over the server's. */
        const val ORGANIZATION_LIMIT_REACHED =
            "Server restarted while RUNNING; the organization's concurrent-session limit is reached — use Retry & continue"
    }
}
