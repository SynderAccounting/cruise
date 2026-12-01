package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

@Service
class DeliveryQueueService(
    private val taskRepository: DeliveryTaskRepository,
    private val deliveryService: DeliveryService,
    private val agentSessionManager: AgentSessionManager,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
) {
    /** A queued task the local-session gate holds back: its project, and why (said once in the task's log). */
    private data class Hold(
        val projectId: UUID?,
        val reason: String,
    )

    /** The queued tasks the gate holds back, by task. */
    private val held = ConcurrentHashMap<UUID, Hold>()

    /**
     * A person's Enqueue: refused with the local-session gate's sentence (a 409) when the queue would never start the
     * task, i.e. its phase runs here where its organization's sessions do not, or its project is archived
     * ([DeliveryService.enqueueRefusal]). A missing or paused Claude subscription is waited for in the queue instead.
     */
    fun enqueueByHand(taskId: UUID) {
        taskRepository.findById(taskId).orElse(null)?.let { task ->
            deliveryService.enqueueRefusal(task)?.let { throw LocalSessionRefused(it) }
        }
        enqueue(taskId)
    }

    /**
     * Enqueues a task for auto-start when a session slot is free. Throws for a task with no repo targets: it could never
     * start, and queueing it would hide that behind a retry loop.
     */
    fun enqueue(taskId: UUID) {
        val issueKey =
            taskWriter.update(taskId) { task ->
                if (task.repoTargets.isEmpty()) {
                    throw IllegalStateException(NO_REPOS_MESSAGE)
                }
                task.queued = true
                task.queuedAt = java.time.Instant.now()
                task.queueStartFailures = 0
                task.issueKey
            } ?: return
        logger.info { "Enqueued $issueKey for auto-start" }
    }

    /**
     * Starts the next pending task if a session slot is free; runs every 30 seconds.
     *
     * The start clears `queued` itself ([DeliveryService.startPhase] once its guards pass). A failed start is answered
     * on the task as it is afterwards, never on the copy loaded before: one that recorded FAILED keeps it and leaves
     * the queue, and only a start refused before it changed anything goes back in, at the end. A start refused only
     * because another took the last free slot meanwhile ([NoFreeSessionSlot]) is no failed start: the task keeps its
     * place, uncounted.
     *
     * A pass runs as one project ([com.synder.cruise.delivery.config.jobs.QueueJob]) and does nothing, silently, while
     * the server's slots are all in use. While the organization is at its own limit ([AgentSessionManager.organizationFull])
     * its tasks that would run here wait too, and only one whose phase goes to an external agent, which takes no slot
     * here, may start ([DeliveryService.runsHere]).
     */
    fun processQueue() {
        val activeSessions = agentSessionManager.getActiveSessionCount()
        val max = deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)
        if (activeSessions >= max) return
        val organizationFull = agentSessionManager.organizationFull()

        // A task the local-session gate would refuse stays queued, untouched, and is not a failed start
        // (DeliveryService.localStartRefusal); the next one that may start goes first. So does one that would run here
        // while the organization is at its limit, passed over before the gate is asked so nothing is said of it.
        val queued = taskRepository.findByQueuedTrue()
        forgetLeft(queued)
        val next =
            queued
                .filter { it.phaseStatus == PhaseStatus.PENDING && it.phase != DeliveryPhase.DONE }
                .sortedBy { it.queuedAt }
                .firstOrNull { !(organizationFull && deliveryService.runsHere(it)) && startsHere(it) } ?: return
        val id = next.id!!
        logger.info { "Dequeuing ${next.issueKey} — starting ${next.phase} phase" }

        // A task with no repositories can never start; re-queueing it would retry every 30s forever, so fail it visibly.
        if (next.repoTargets.isEmpty()) {
            taskWriter.update(id) { task ->
                task.queued = false
                task.queuedAt = null
                task.phaseStatus = PhaseStatus.FAILED
            }
            taskLog.append(id, "\n--- AUTO-START ABORTED ---\n$NO_REPOS_MESSAGE\n")
            logger.warn { "Auto-start aborted for ${next.issueKey}: no repo targets — marked FAILED" }
            return
        }

        try {
            // A phase whose session Claude's limit ended continues where it stopped, as Retry & continue would
            // (waitForSubscription); any other starts afresh.
            if (continues(next)) deliveryService.continuePhase(id) else deliveryService.startPhase(id)
        } catch (e: NoFreeSessionSlot) {
            // Refused before anything was written, and nothing of the task was wrong: it stays as it is, its place kept.
            logger.info { "Queue: ${next.issueKey} stays queued — ${e.reason}" }
        } catch (e: Exception) {
            logger.warn { "Failed to auto-start ${next.issueKey}: ${e.message}" }
            var gaveUp = false
            taskWriter.update(id) { task ->
                val nothingStarted = task.phase == next.phase && task.phaseStatus == PhaseStatus.PENDING
                if (nothingStarted) task.queueStartFailures += 1
                // Past the limit a start that fails every time leaves the queue, failed, with the reason where people look.
                gaveUp = nothingStarted && task.queueStartFailures >= MAX_START_FAILURES
                task.queued = nothingStarted && !gaveUp
                task.queuedAt = if (task.queued) Instant.now() else null
                if (gaveUp) task.phaseStatus = PhaseStatus.FAILED
            }
            if (gaveUp) {
                taskLog.append(
                    id,
                    "\n--- AUTO-START GAVE UP ---\n$MAX_START_FAILURES starts from the queue failed in a row; the last: ${e.message}\n" +
                        "Retry & continue starts the phase again.\n",
                )
            }
        }
    }

    /**
     * Whether [task] may start now as far as the local-session gate goes. A refusal is said once per task and reason
     * (server log and the task's log) and again only when the reason changes or the task left the queue and came back.
     */
    private fun startsHere(task: DeliveryTask): Boolean {
        val refusal = deliveryService.localStartRefusal(task)
        val id = task.id ?: return refusal == null
        if (refusal == null) {
            held.remove(id)
            return true
        }
        if (held.put(id, Hold(task.projectId, refusal))?.reason != refusal) {
            logger.info { "Queue: ${task.issueKey} stays queued — $refusal" }
            taskLog.append(id, "\n--- Queued, not started: $refusal ---\n")
        }
        return false
    }

    /**
     * Forgets holds of this pass's project whose tasks left its [queued] ones, so a task that comes back is told its
     * reason again. Another project's holds belong to its own pass.
     */
    private fun forgetLeft(queued: List<DeliveryTask>) {
        val project = TenantContext.get()?.projectId
        val still = queued.mapNotNullTo(HashSet()) { it.id }
        held.entries.removeIf { (id, hold) -> hold.projectId == project && id !in still }
    }

    private fun continues(task: DeliveryTask): Boolean =
        StartRequest.decode(task.startRequest)?.let { it.continueMode && it.phase == task.phase } == true

    fun getQueuePosition(taskId: UUID): Int? {
        val queuedTasks =
            taskRepository
                .findByQueuedTrue()
                .sortedBy { it.queuedAt }
        val idx = queuedTasks.indexOfFirst { it.id == taskId }
        return if (idx >= 0) idx + 1 else null
    }

    companion object {
        /** Failed auto-starts in a row after which a task leaves the queue, failed (about 2.5 minutes of tries). */
        const val MAX_START_FAILURES = 5

        const val NO_REPOS_MESSAGE =
            "Task has no repositories — set the affected repositories on the task before starting or queueing it"

        /**
         * Puts [task]'s phase, whose session Claude's limit ended, at the front of the queue: PENDING, with a start that
         * continues it ([StartRequest] in CONTINUE mode, cleared by a Start or any move of the phase). The queue holds it
         * while the gate refuses the project's Claude work, then continues it as Retry & continue would. No counter moves.
         */
        internal fun waitForSubscription(task: DeliveryTask) {
            task.phaseStatus = PhaseStatus.PENDING
            task.queued = true
            task.queuedAt = Instant.EPOCH
            task.startRequest =
                StartRequest(
                    phase = task.phase,
                    guidance = null,
                    expertMode = task.isExpertMode(task.phase),
                    runPreStartHooks = false,
                    continueMode = true,
                    clearsDiscardedAttempts = false,
                ).encode()
        }
    }
}
