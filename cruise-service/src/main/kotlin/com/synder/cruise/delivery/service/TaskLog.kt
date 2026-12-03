package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The one writer of a task's log and of its activity time ([DeliveryTask.lastActivityAt]), and the one reader of the log.
 *
 * The log is not on [DeliveryTask]: a list, a background pass or a write that loads a task never loads its log, which can
 * be megabytes. It is read here, when something needs it — the Log tab a piece at a time ([since]), a session's completion
 * the whole of it ([text]), a check for a line already written in the database itself ([contains]).
 *
 * Every write is a statement on the row ([DeliveryTaskRepository.appendLog] and its siblings) rather than a field set on
 * an entity for a later save to carry. A save merges the whole copy it is handed, every field as it was when that copy
 * was loaded, so a value that travelled with saves was only ever as current as the copy: a session's output, written as it
 * came, was erased whenever something that had loaded the task before it saved the task after it, and the activity time
 * the idle watchdog reads went back with it. Given the entity, the activity time is set on it as well, so code later in
 * the same flow reads what it wrote. A task without an id has no row yet, and so no log to write to.
 */
@Component
class TaskLog(
    private val repository: DeliveryTaskRepository,
) {
    /** Appends [text] to [task]'s log; [activity] also stamps now as its last activity — output, as opposed to a marker. */
    fun append(
        task: DeliveryTask,
        text: String,
        activity: Boolean = false,
    ) {
        val at = Instant.now()
        val id = task.id
        if (id == null) {
            logger.warn { "${task.issueKey} has no row yet: a line of its log was not written" }
        } else {
            write(id, text, at.takeIf { activity })
        }
        if (activity) task.lastActivityAt = at
    }

    /** [append] for a caller that holds only the id — a session's reader thread, an agent's log chunk. Loads nothing. */
    fun append(
        id: UUID,
        text: String,
        activity: Boolean = false,
    ) {
        write(id, text, if (activity) Instant.now() else null)
    }

    /**
     * Replaces [task]'s whole log with [text]; null clears it, for a phase that starts from a blank page. The log replaced
     * is archived as [phase]'s — the task's own phase unless the caller has moved it already — gone for [reason].
     */
    fun replace(
        task: DeliveryTask,
        text: String?,
        reason: LogArchiveReason,
        phase: DeliveryPhase = task.phase,
    ) {
        task.id?.let { repository.replaceLog(it, text, phase.name, reason.name) }
    }

    /** [task]'s whole log as the row holds it now; empty when it has none, or no row yet. */
    fun text(task: DeliveryTask): String = task.id?.let(repository::logOf).orEmpty()

    /** Whether [task]'s log holds [text], asked of the database: the log stays where it is. False with no row yet. */
    fun contains(
        task: DeliveryTask,
        text: String,
    ): Boolean = task.id?.let { repository.logContains(it, text) } == true

    /**
     * Task [id]'s log past its first [after] characters — what a follower has not read yet — or the whole log, from 0,
     * when [epoch] is not the log's own any more (a start, an approval or a full rework replaced it), when [after] is past
     * its end, or when no epoch came with it. Characters are the database's: a follower hands back the [TaskLogSlice.length]
     * it was given, never a length it counted itself. Null when the task is gone.
     */
    fun since(
        id: UUID,
        after: Int = 0,
        epoch: Int? = null,
    ): TaskLogSlice? {
        // The database is asked for the text from `after + 1`, which past this would overflow its integer.
        require(after in 0 until Int.MAX_VALUE) { "after must be a character offset from 0 to ${Int.MAX_VALUE - 1}" }
        // The id may come from a URL; the log's own SQL is not filtered by project, the repository is.
        if (!repository.existsById(id)) return null
        val row = repository.logSince(id, after) ?: return null
        if (after == 0 || (row.epoch == epoch && after <= row.length)) return TaskLogSlice(row.text, after, row.length, row.epoch)
        return repository.logSince(id, 0)?.let { TaskLogSlice(it.text, 0, it.length, it.epoch) }
    }

    /** Records [at] as [task]'s last activity, which the idle watchdog measures a session's silence from. */
    fun touch(
        task: DeliveryTask,
        at: Instant,
    ) {
        task.id?.let { repository.touchActivity(it, at) }
        task.lastActivityAt = at
    }

    /** [touch] for a caller that holds only the id. */
    fun touch(
        id: UUID,
        at: Instant,
    ) {
        repository.touchActivity(id, at)
    }

    private fun write(
        id: UUID,
        text: String,
        activityAt: Instant?,
    ) {
        if (activityAt == null) repository.appendLog(id, text) else repository.appendLogWithActivity(id, text, activityAt)
    }
}
