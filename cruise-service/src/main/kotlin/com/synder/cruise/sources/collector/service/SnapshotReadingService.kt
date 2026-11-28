package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.Integration
import com.synder.cruise.sources.PhaseReadingConfig
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.domain.SnapshotReadingChoice
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SnapshotReadingChoiceRepository
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * Whether a task's phases read the snapshot of its sources besides the Jira excerpt — `sources.phases` decides: `off`
 * none does, as before; `per-task` the tasks switched on ([choose]); `all` every task. A setting the portal cannot read
 * is off. A phase that reads the snapshot and finds none finished waits for one, a few minutes at most ([forPhase]); past
 * that, or with the collector off, it reads the excerpt, and its log says why. A snapshot Jira changed since is read as it
 * is, saying so.
 */
@Service
class SnapshotReadingService(
    private val sources: SourceSettings,
    private val choices: SnapshotReadingChoiceRepository,
    private val snapshots: SourceSnapshotRepository,
    private val sourceCollectorService: SourceCollectorService,
    private val folder: SnapshotFolder,
    transactionManager: PlatformTransactionManager,
) {
    /** Each look at a snapshot being collected is a read of its own: what an earlier look saw must not be what this one sees. */
    private val freshRead =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
            isReadOnly = true
        }

    /** How a wait sleeps, and what time it is: a test's clock moves only when it sleeps. */
    internal var sleep: (Long) -> Unit = Thread::sleep
    internal var now: () -> Long = System::currentTimeMillis

    fun mode(): PhaseReadMode =
        try {
            when (sources.phases().read) {
                PhaseReadingConfig.ALL -> PhaseReadMode.ALL
                PhaseReadingConfig.PER_TASK -> PhaseReadMode.PER_TASK
                else -> PhaseReadMode.OFF
            }
        } catch (e: Exception) {
            logger.warn { "sources: the phases read the Jira excerpt — sources.phases cannot be used: ${e.message}" }
            PhaseReadMode.OFF
        }

    /** How long a phase waits for a snapshot being collected — 0 when the setting cannot be read: no phase waits then. */
    fun waitSeconds(): Int = runCatching { sources.phases().waitSeconds }.getOrDefault(0)

    /** Whether [task] is switched on — what counts while the mode is per-task. */
    fun chosen(task: DeliveryTask): Boolean = choices.existsById(task.id!!)

    /** Whether [task]'s phases read its snapshot now. */
    fun reads(task: DeliveryTask): Boolean =
        when (mode()) {
            PhaseReadMode.OFF -> false
            PhaseReadMode.ALL -> true
            PhaseReadMode.PER_TASK -> chosen(task)
        }

    /** Switches [task] on or off for the per-task mode, as [by]. */
    fun choose(
        task: DeliveryTask,
        on: Boolean,
        by: String,
    ) {
        val id = task.id!!
        when {
            on && !choices.existsById(id) -> choices.save(SnapshotReadingChoice(id, by))
            !on && choices.existsById(id) -> choices.deleteById(id)
        }
    }

    /** [task]'s newest finished snapshot, as a phase reads it — or null when it has none. */
    fun current(task: DeliveryTask): PhaseSnapshot? =
        snapshots.findFirstByTaskIdAndStatusInOrderByNumberDesc(task.id!!, SnapshotStatus.FINISHED)?.let { view(task, it) }

    /**
     * What a phase of [task] about to start reads — null when its phases read the excerpt, as before. Reading the
     * snapshot, it takes the newest finished one; with none, it asks the collector for one and waits for it, up to
     * `waitSeconds`, calling [checkpoint] between looks so a cancelled start stops there. A collection that fails or
     * outlasts the wait, or a collector that is off, leaves the phase on the excerpt — the note says which — and so does
     * a database that fails a look: no start is refused over its sources. What [checkpoint] throws is thrown on as it is.
     */
    fun forPhase(
        task: DeliveryTask,
        checkpoint: () -> Unit,
    ): PhaseSources? {
        var stopped: Throwable? = null
        val guarded = {
            try {
                checkpoint()
            } catch (e: Throwable) {
                stopped = e
                throw e
            }
        }
        return try {
            look(task, guarded)
        } catch (e: Exception) {
            if (e === stopped) throw e
            logger.warn(e) { "sources: the snapshot of ${task.issueKey} could not be looked up for a phase start" }
            PhaseSources(null, "the snapshot of ${task.issueKey} could not be looked up (${e.message}): this phase reads the Jira excerpt")
        }
    }

    private fun look(
        task: DeliveryTask,
        checkpoint: () -> Unit,
    ): PhaseSources? {
        if (!reads(task)) return null
        val key = task.issueKey
        current(task)?.let { return PhaseSources(it, noteOf(key, it)) }
        val wait = waitSeconds()
        if (wait == 0) return PhaseSources(null, "$key has no finished snapshot, and phases wait for none: this phase reads the Jira excerpt")
        val asked =
            sourceCollectorService.request(task, SnapshotTrigger.PHASE_START, PHASE_START)
                ?: return PhaseSources(null, "$key has no finished snapshot, and the source collector is off: this phase reads the Jira excerpt")
        val deadline = now() + wait * MILLIS
        while (now() < deadline) {
            checkpoint()
            sleep(POLL_MILLIS)
            val row = freshRead.execute { snapshots.findById(asked.id!!).orElse(null) } ?: break
            when (row.status) {
                SnapshotStatus.READY, SnapshotStatus.PARTIAL -> return view(task, row).let { PhaseSources(it, noteOf(key, it)) }
                SnapshotStatus.FAILED ->
                    return PhaseSources(null, "snapshot ${row.number} of $key failed (${row.error}): this phase reads the Jira excerpt")
                else -> Unit
            }
        }
        return PhaseSources(null, "snapshot ${asked.number} of $key was not ready in $wait s: this phase reads the Jira excerpt")
    }

    /**
     * The snapshot an external agent, or a session other than a phase's own, working on [task] is pointed at: its newest
     * finished one, when its phases read it — else null, and the work order or the prompt is what it always was. Never
     * waits, and never throws: no work is refused over its sources.
     */
    fun toRead(task: DeliveryTask): PhaseSnapshot? =
        try {
            if (reads(task)) current(task) else null
        } catch (e: Exception) {
            logger.warn { "sources: the snapshot of ${task.issueKey} could not be looked up: ${e.message}" }
            null
        }

    /**
     * A phase of [task] handed to an external agent: when it reads the snapshot and has none finished, one is asked for —
     * never waited for here; the agent's queue holds the run back meanwhile ([holdsBack]). Answers the snapshot asked
     * for, or null when none was. Never throws.
     */
    fun askFor(task: DeliveryTask): SourceSnapshot? =
        try {
            if (reads(task) && current(task) == null) sourceCollectorService.request(task, SnapshotTrigger.PHASE_START, PHASE_START) else null
        } catch (e: Exception) {
            logger.warn { "sources: a snapshot of ${task.issueKey} could not be asked for: ${e.message}" }
            null
        }

    /**
     * Whether a run of [task] queued at [queuedAt] waits before an agent may take it: while its phases read the snapshot,
     * none is finished, one is being collected, and `waitSeconds` since [queuedAt] have not passed. Past that the run is
     * offered as it is, and the agent reads the Jira excerpt. Never throws.
     */
    fun holdsBack(
        task: DeliveryTask,
        queuedAt: Instant?,
    ): Boolean =
        try {
            val wait = waitSeconds()
            queuedAt != null &&
                wait > 0 &&
                now() < queuedAt.toEpochMilli() + wait * MILLIS &&
                reads(task) &&
                current(task) == null &&
                snapshots.findFirstByTaskIdAndStatusIn(task.id!!, SnapshotStatus.ACTIVE) != null
        } catch (e: Exception) {
            logger.warn { "sources: whether a run of ${task.issueKey} waits for its snapshot could not be told: ${e.message}" }
            false
        }

    private fun view(
        task: DeliveryTask,
        snapshot: SourceSnapshot,
    ) = PhaseSnapshot(
        number = snapshot.number,
        status = snapshot.status,
        dir = folder.of(task.issueKey, snapshot.number).toAbsolutePath(),
        collectedAt = snapshot.finishedAt,
        staleSince = snapshot.staleSince,
        connectors = runCatching { sources.snapshotConnectors() }.getOrDefault(Integration.SNAPSHOT_CONNECTORS),
        // The section as written, on or off: the prompts name the connector whenever the organization may use it.
        dataApiName = runCatching { sources.dataApiSection()?.name }.getOrNull(),
    )

    private fun noteOf(
        key: String,
        snapshot: PhaseSnapshot,
    ): String =
        "this phase reads snapshot ${snapshot.number} of $key (${snapshot.status}" +
            (snapshot.collectedAt?.let { ", collected ${MINUTE.format(it)}" } ?: "") + ")" +
            (snapshot.staleSince?.let { " — Jira changed since ${MINUTE.format(it)}" } ?: "")

    companion object {
        private const val PHASE_START = "phase start"
        private const val POLL_MILLIS = 2_000L
        private const val MILLIS = 1_000L
        private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)
    }
}
