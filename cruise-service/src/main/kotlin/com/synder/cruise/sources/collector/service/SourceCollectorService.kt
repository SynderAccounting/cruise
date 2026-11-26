package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.CollectorConfig
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.CollectionOutcome
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.SourceCollectorRunner
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The source collector: a process of its own that gathers everything about a task into a snapshot
 * ([SnapshotCollection]) — asked for by a phase start of a task that has none, by Refresh on the task's Sources tab, or
 * by a full rework from the first phase. A request is a QUEUED row; the collector's own threads ([SourceCollectorRunner])
 * claim and collect it, so nothing that asks ever waits, and no phase holds a session slot for it.
 *
 * Off until `sources.collector.enabled`: then nothing is collected, and a setting that cannot be read switches nothing on.
 */
@Service
class SourceCollectorService(
    private val snapshots: SourceSnapshotRepository,
    private val tasks: DeliveryTaskRepository,
    private val sources: SourceSettings,
    private val collection: SnapshotCollection,
    private val folder: SnapshotFolder,
    private val jira: JiraClient,
    private val runner: SourceCollectorRunner,
    transactionManager: PlatformTransactionManager,
) {
    /** Each write commits on its own: a request answers only once its row is there for a collector thread to claim. */
    private val ownTransaction =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** The collector's setting — null when it cannot be read, which switches nothing on. */
    fun config(): CollectorConfig? =
        runCatching { sources.collector() }
            .onFailure { logger.warn { "sources: the collector's setting cannot be used, so it collects nothing: ${it.message}" } }
            .getOrNull()

    /**
     * Asks for a snapshot of [task], for [trigger], by [by]: a QUEUED row, collected on the collector's threads. Answers it —
     * or the snapshot already queued or being collected, which is the one this request gets — and null when the collector
     * is off.
     */
    fun request(
        task: DeliveryTask,
        trigger: SnapshotTrigger,
        by: String,
    ): SourceSnapshot? {
        if (config()?.enabled != true) return null
        val taskId = task.id ?: return null
        val (snapshot, queued) =
            try {
                ownTransaction.execute {
                    snapshots.findFirstByTaskIdAndStatusIn(taskId, SnapshotStatus.ACTIVE)?.let { return@execute it to false }
                    snapshots.saveAndFlush(SourceSnapshot(taskId, snapshots.lastNumber(taskId) + 1, trigger, by)) to true
                }!!
            } catch (_: DataIntegrityViolationException) {
                // Another request queued one between the look and the insert: that one is this request's snapshot.
                return snapshots.findFirstByTaskIdAndStatusIn(taskId, SnapshotStatus.ACTIVE)
            }
        if (queued) {
            logger.info { "sources: snapshot ${snapshot.number} of ${task.issueKey} queued ($trigger, $by)" }
            submit(snapshot.id!!)
        }
        return snapshot
    }

    /**
     * A phase of [task] is starting. A task without a usable snapshot gets one, when `collectOnPhaseStart` says so; one that
     * has a snapshot has it checked against Jira, and marked stale when the issue changed since — never collected again
     * by itself. Called on the thread that prepares the phase: it only reads a row and queues work, and never throws.
     */
    fun onPhaseStart(task: DeliveryTask) {
        try {
            val config = config()?.takeIf { it.enabled } ?: return
            val taskId = task.id ?: return
            val latest = snapshots.findFirstByTaskIdOrderByNumberDesc(taskId)
            when {
                latest == null || latest.status == SnapshotStatus.FAILED ->
                    if (config.collectOnPhaseStart) request(task, SnapshotTrigger.PHASE_START, PHASE_START)
                latest.status.active || latest.staleSince != null || latest.jiraUpdatedAt == null -> Unit
                else -> runner.submit { checkStale(latest.id!!, task.issueKey) }
            }
        } catch (e: Exception) {
            logger.warn { "sources: the phase start of ${task.issueKey} could not ask for its snapshot: ${e.message}" }
        }
    }

    /** Collects queued snapshot [id] — only on the thread that claims it; any other finds it taken and does nothing. */
    internal fun collect(id: UUID) {
        if (snapshots.claim(id, Instant.now()) == 0) return
        val snapshot = snapshots.findById(id).orElse(null) ?: return
        val task = tasks.findById(snapshot.taskId).orElse(null)
        val outcome =
            if (task == null) {
                CollectionOutcome(SnapshotStatus.FAILED, "the task is gone", null)
            } else {
                try {
                    collection.run(snapshot, task)
                } catch (e: Exception) {
                    logger.warn(e) { "sources: snapshot ${snapshot.number} of ${task.issueKey} failed" }
                    CollectionOutcome(SnapshotStatus.FAILED, "the collection failed: ${e.message}", null)
                }
            }
        val finished =
            ownTransaction.execute {
                snapshots.findById(id).orElse(null)?.let {
                    it.finish(outcome.status, outcome.error, outcome.jiraUpdatedAt)
                    snapshots.save(it)
                }
            }
        // Deleted while it was collected — with its task, or by the retention: what it wrote goes too.
        if (finished == null && task != null) runCatching { folder.delete(task.issueKey, snapshot.number) }
        logger.info { "sources: snapshot ${snapshot.number} of ${task?.issueKey} ${outcome.status}${outcome.error?.let { ": $it" } ?: ""}" }
        runCatching { sweep() }.onFailure { logger.warn { "sources: sweep after a collection failed: ${it.message}" } }
    }

    /**
     * Deletes [snapshot] of [task]: its row — its items go with it — then its folder; a folder that cannot go now is removed
     * by the sweep, which removes every folder with no row behind it. Only a finished or failed snapshot: the caller refuses
     * one being collected. Numbers count the snapshots there are, so one deleted from the top is given out again.
     */
    fun delete(
        task: DeliveryTask,
        snapshot: SourceSnapshot,
    ) {
        ownTransaction.execute { snapshots.delete(snapshot) }
        runCatching { folder.delete(task.issueKey, snapshot.number) }
            .onFailure {
                logger.warn { "sources: the folder of snapshot ${snapshot.number} of ${task.issueKey} stays until the sweep: ${it.message}" }
            }
        logger.info { "sources: snapshot ${snapshot.number} of ${task.issueKey} deleted" }
    }

    /**
     * After a restart: a collection the restart cut short is collected again from scratch, a queued one is handed to the
     * threads — or both are failed when the collector has been switched off since, so none waits forever. Then the sweep;
     * the hourly one is scheduled by whoever runs this at startup ([sweepEvery]).
     */
    fun recover() {
        val enabled = config()?.enabled == true
        for (snapshot in snapshots.findByStatusIn(SnapshotStatus.ACTIVE)) {
            if (!enabled) {
                ownTransaction.execute { snapshots.save(snapshot.also { it.finish(SnapshotStatus.FAILED, OFF, null) }) }
                continue
            }
            if (snapshot.status == SnapshotStatus.COLLECTING) {
                ownTransaction.execute {
                    snapshots.save(
                        snapshot.also {
                            it.status = SnapshotStatus.QUEUED
                            it.startedAt = null
                        },
                    )
                }
            }
            submit(snapshot.id!!)
        }
        runCatching { sweep() }.onFailure { logger.warn { "sources: sweep at startup failed: ${it.message}" } }
    }

    /**
     * Removes what may not stay: the snapshots of tasks finished longer ago than `keepDaysAfterDone` — they hold customer
     * data, and nothing reads them after — and every folder with no task or no row behind it: a deleted task's, a
     * collection the portal lost. Without a usable setting, only the folders.
     */
    fun sweep() {
        config()?.let { config ->
            val cutoff = Instant.now().minus(Duration.ofDays(config.keepDaysAfterDone.toLong()))
            for (snapshot in snapshots.ofTasksCompletedBefore(cutoff).filterNot { it.status.active }) {
                val key = tasks.findById(snapshot.taskId).orElse(null)?.issueKey
                snapshots.delete(snapshot)
                key?.let { folder.delete(it, snapshot.number) }
            }
        }
        for (key in folder.keys()) {
            val task = tasks.findByIssueKey(key)
            if (task == null) {
                folder.deleteTask(key)
                continue
            }
            val kept = snapshots.findByTaskIdOrderByNumberDesc(task.id!!).map { it.number }.toSet()
            folder.numbers(key).filterNot { it in kept }.forEach { folder.delete(key, it) }
        }
    }

    /**
     * Hands [pass] to the collector's sweep thread, once an hour — [pass] wrapped so that whatever it throws, even an
     * [Error], is logged rather than left to escape: the scheduler that runs it (`scheduleWithFixedDelay`) cancels the
     * task for good on anything it does not catch itself.
     */
    fun sweepEvery(pass: () -> Unit) =
        runner.every(SWEEP_EVERY) {
            runCatching { pass() }.onFailure { logger.warn(it) { "sources: the hourly sweep's pass failed: ${it.message}" } }
        }

    /** [sweep], a failure logged rather than thrown: the hourly pass must survive one bad run. */
    fun sweepQuietly() {
        runCatching { sweep() }.onFailure { logger.warn { "sources: hourly sweep failed: ${it.message}" } }
    }

    private fun submit(id: UUID) =
        runner.submit {
            try {
                collect(id)
            } catch (e: Exception) {
                logger.warn(e) { "sources: snapshot $id could not be collected" }
            }
        }

    /** Marks snapshot [snapshotId] stale when issue [issueKey] changed in Jira after it was read. */
    private fun checkStale(
        snapshotId: UUID,
        issueKey: String,
    ) {
        try {
            val updated = jira.issueUpdatedAt(issueKey) ?: return
            ownTransaction.execute {
                val snapshot = snapshots.findById(snapshotId).orElse(null) ?: return@execute
                val read = snapshot.jiraUpdatedAt ?: return@execute
                if (snapshot.staleSince == null && updated.isAfter(read)) {
                    snapshot.staleSince = Instant.now()
                    snapshots.save(snapshot)
                    logger.info { "sources: snapshot ${snapshot.number} of $issueKey is stale — Jira changed at $updated" }
                }
            }
        } catch (e: Exception) {
            logger.warn { "sources: could not check whether $issueKey changed since its snapshot: ${e.message}" }
        }
    }

    private companion object {
        const val PHASE_START = "phase start"
        const val OFF = "the source collector is off"
        val SWEEP_EVERY: Duration = Duration.ofHours(1)
    }
}
