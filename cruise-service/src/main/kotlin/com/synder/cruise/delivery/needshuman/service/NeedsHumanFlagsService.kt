package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanDecision
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.repository.NeedsHumanFlagRepository
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The flags that stop a task for a person ([NeedsHumanFlag]). A task with a flag nobody settled is held: its autopilot does
 * not advance it and Cruise starts no work of its own on its pull requests — no round of review comments, no CI fix, no
 * review summary — until a person lets Cruise go on or takes the task over ([NeedsHumanDecisionsService]). Raising one says so in
 * the task's log and tells the task's people ([EventType.NEEDS_HUMAN]); a reason already standing is not raised twice.
 */
@Service
class NeedsHumanFlagsService(
    private val flags: NeedsHumanFlagRepository,
    private val taskLog: TaskLog,
    private val notifierService: NotifierService,
) {
    /** Whether [taskId] waits for a person: a flag of it nobody settled. */
    fun isHeld(taskId: UUID): Boolean = flags.existsByTaskIdAndClearedAtIsNull(taskId)

    /** [taskId]'s flags nobody settled, oldest first. */
    fun open(taskId: UUID): List<NeedsHumanFlag> = flags.findByTaskIdAndClearedAtIsNullOrderByCreatedAtAsc(taskId)

    /**
     * Stops [task] for a person: [reason], said in [detail] (a sentence or two, ending with a full stop), raised by
     * [raisedBy], about [repo]'s pull request [prNumber] when it is one's. Nothing when a flag of [reason] for [repo] stands
     * already — nor, [once], when one that said the same was ever raised: an agent's line read again is not a new stop.
     * True when this raised one.
     */
    fun raise(
        task: DeliveryTask,
        reason: NeedsHumanReason,
        detail: String,
        raisedBy: String,
        repo: String? = null,
        prNumber: Int? = null,
        once: Boolean = false,
    ): Boolean {
        val id = task.id ?: return false
        if (open(id).any { it.reason == reason && it.repo == repo }) return false
        if (once && flags.findByTaskIdAndReason(id, reason).any { it.repo == repo && it.detail == detail }) return false
        try {
            flags.saveAndFlush(NeedsHumanFlag(id, reason, detail, raisedBy.take(RAISED_BY_MAX), repo, prNumber))
        } catch (_: DataIntegrityViolationException) {
            // Raised by another pass in the meantime: it stands, which is all this wanted.
            return false
        }
        val where = repo?.let { r -> " — $r" + (prNumber?.let { " #$it" }.orEmpty()) }.orEmpty()
        taskLog.append(task, "\n--- NEEDS A PERSON: ${reason.title}$where\n$detail\n$HELD ---\n")
        logger.info { "${task.issueKey}: needs a person — ${reason.title}$where" }
        notifierService.notify(
            NotificationEvent(EventType.NEEDS_HUMAN, task, mapOf("reason" to reason.title, "detail" to detail), phase = task.phase),
        )
        return true
    }

    /**
     * Settles every flag of [taskId] nobody settled yet as [decision] by [by], with their [comment]; answers the ones this
     * settled — none of those somebody settled meanwhile, so two answers at once act once.
     */
    fun settle(
        taskId: UUID,
        decision: NeedsHumanDecision,
        by: String,
        comment: String?,
    ): List<NeedsHumanFlag> = settleWhere(open(taskId), decision, by, comment)

    /** Clears [task]'s standing flag of [reason] that Cruise saw go away by itself, saying [why]; true when there was one. */
    fun clearByCruise(
        task: DeliveryTask,
        reason: NeedsHumanReason,
        why: String,
    ): Boolean = clearByCruise(task, why) { it.reason == reason }

    /**
     * Clears [task]'s standing flags that [matches] picks, whose cause is gone — the task is done, a person asked for changes,
     * its pull request was merged or replaced — saying [why]; true when there was one.
     */
    fun clearByCruise(
        task: DeliveryTask,
        why: String,
        matches: (NeedsHumanFlag) -> Boolean = { true },
    ): Boolean {
        val cleared = settleWhere(open(task.id ?: return false).filter(matches), NeedsHumanDecision.CLEARED_BY_CRUISE, CRUISE, why)
        if (cleared.isEmpty()) return false
        val reasons = cleared.joinToString("; ") { it.reason.title + (it.repo?.let { repo -> " ($repo)" }.orEmpty()) }
        taskLog.append(task, "\n--- NO LONGER NEEDS A PERSON: $reasons — $why ---\n")
        logger.info { "${task.issueKey}: $reasons cleared — $why" }
        return true
    }

    /** What people wrote when they let Cruise go on past a stop of [taskId], newest first: the next round's agent reads it. */
    fun continueNotes(taskId: UUID): List<String> =
        flags
            .findByTaskIdAndDecisionOrderByClearedAtDesc(taskId, NeedsHumanDecision.CONTINUE)
            .mapNotNull { it.comment?.trim()?.ifEmpty { null } }
            .distinct()
            .take(NOTES_KEPT)

    /** When a person last let Cruise go on past [reason] on [repo]'s pull request [prNumber]; null when nobody did. */
    fun lastContinued(
        taskId: UUID,
        reason: NeedsHumanReason,
        repo: String,
        prNumber: Int,
    ): Instant? =
        flags
            .findByTaskIdAndReason(taskId, reason)
            .filter { it.repo == repo && it.prNumber == prNumber && it.decision == NeedsHumanDecision.CONTINUE }
            .mapNotNull { it.clearedAt }
            .maxOrNull()

    private fun settleWhere(
        standing: List<NeedsHumanFlag>,
        decision: NeedsHumanDecision,
        by: String,
        comment: String?,
    ): List<NeedsHumanFlag> {
        val at = Instant.now()
        val note = comment?.trim()?.ifEmpty { null }
        return standing.filter { flags.settleIfOpen(it.id!!, decision, by, note, at) == 1 }.onEach { it.settle(decision, by, note, at) }
    }

    /** How many times a person let Cruise go on past the review round limit of [repo]'s pull request [prNumber]. */
    fun roundLimitsPassed(
        taskId: UUID,
        repo: String,
        prNumber: Int,
    ): Int =
        flags.findByTaskIdAndReason(taskId, NeedsHumanReason.REVIEW_ROUND_LIMIT).count {
            it.repo == repo && it.prNumber == prNumber && it.decision == NeedsHumanDecision.CONTINUE
        }

    /** Whether a flag of [reason] was raised on [taskId] after [after]. */
    fun raisedSince(
        taskId: UUID,
        reason: NeedsHumanReason,
        after: Instant,
    ): Boolean = flags.existsByTaskIdAndReasonAndCreatedAtAfter(taskId, reason, after)

    companion object {
        /** Who settled a flag Cruise cleared itself. */
        const val CRUISE = "Cruise"

        /** What a held task waits for, as its log says it. */
        const val HELD =
            "The autopilot and Cruise's own work on the pull requests wait until a person lets Cruise go on or takes the task over."

        /** What an autopilot that does not advance a held task says in its log. */
        const val AUTOPILOT_WAITS = "the autopilot waits: the task needs a person"

        private const val RAISED_BY_MAX = 100
        private const val NOTES_KEPT = 3
    }
}
