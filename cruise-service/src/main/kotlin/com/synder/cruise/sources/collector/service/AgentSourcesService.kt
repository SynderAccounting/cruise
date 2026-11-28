package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.SourceKinds
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import java.nio.file.Path
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

/**
 * A task's snapshot for the external agent working on it — read through the execution it holds, and only while it holds
 * it: an unknown execution is 404, one another agent holds 403, one nobody holds — not yet claimed, or already finished
 * — 409. A QA agent holds no execution: it reads a task in a QA phase it serves, by the task ([qaTask]). A task the
 * collector has no finished snapshot of is 404: the agent works as it did before.
 */
@Service
class AgentSourcesService(
    private val executions: PhaseExecutionRepository,
    private val tasks: DeliveryTaskRepository,
    private val snapshots: SourceSnapshotRepository,
    private val items: SourceItemRepository,
    private val folder: SnapshotFolder,
    private val sources: SourceSettings,
    private val agents: DeliveryAgentRepository,
    private val kinds: SourceKinds,
    private val clones: PortalClones,
) {
    /** Execution [executionId], held by the agent calling. */
    fun held(executionId: UUID): PhaseExecution {
        val execution = executions.findById(executionId).orElse(null) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown execution")
        val caller = SecurityContextHolder.getContext().authentication?.name
        if (execution.state == ExecutionState.CLAIMED && execution.claimedBy != caller) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "execution is claimed by another agent")
        }
        if (execution.state != ExecutionState.CLAIMED) throw ResponseStatusException(HttpStatus.CONFLICT, "execution is not claimed by this agent")
        return execution
    }

    /**
     * Task [taskId], for the QA agent calling: in a QA phase, and one this agent serves. Not in QA is 409 — the task moved
     * on, or never got there — and a phase the agent is not enabled for 403.
     */
    fun qaTask(taskId: UUID): DeliveryTask {
        val task = tasks.findById(taskId).orElse(null) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "unknown task")
        if (!task.phase.isQaPhase) throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} is in ${task.phase}, not a QA phase")
        val caller = SecurityContextHolder.getContext().authentication?.name
        val served = caller?.let { agents.findByName(it) }?.phasesSet().orEmpty()
        if (task.phase.name !in served) throw ResponseStatusException(HttpStatus.FORBIDDEN, "this agent is not enabled for ${task.phase}")
        return task
    }

    /** The task of [execution], and its newest finished snapshot. */
    fun snapshotOf(execution: PhaseExecution): Pair<DeliveryTask, SourceSnapshot> {
        val task =
            execution.taskId?.let { tasks.findById(it).orElse(null) }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "the execution belongs to no task")
        return task to snapshotOf(task)
    }

    /** [task]'s newest finished snapshot. */
    fun snapshotOf(task: DeliveryTask): SourceSnapshot =
        newestFinished(task)
            ?: throw ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "no snapshot of ${task.issueKey}: the portal has not collected its sources — work as before",
            )

    /** [task]'s newest finished snapshot, or null when it has none. */
    fun newestFinished(task: DeliveryTask): SourceSnapshot? =
        snapshots.findFirstByTaskIdAndStatusInOrderByNumberDesc(task.id!!, SnapshotStatus.FINISHED)

    fun index(executionId: UUID): AgentSourcesIndex {
        val execution = held(executionId)
        val (task, snapshot) = snapshotOf(execution)
        return indexOf(task, snapshot, execution.id!!)
    }

    /** The index for a QA agent: the same snapshot, and no budget — a QA agent holds no run to ask in. */
    fun qaIndex(taskId: UUID): AgentSourcesIndex {
        val task = qaTask(taskId)
        return indexOf(task, snapshotOf(task), null)
    }

    /** A file of the snapshot of [taskId], for a QA agent. */
    fun qaFile(
        taskId: UUID,
        path: String,
    ): Path {
        val task = qaTask(taskId)
        val snapshot = snapshotOf(task)
        return folder.resolve(folder.of(task.issueKey, snapshot.number), path)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no file $path in snapshot ${snapshot.number}")
    }

    private fun indexOf(
        task: DeliveryTask,
        snapshot: SourceSnapshot,
        executionId: UUID?,
    ): AgentSourcesIndex {
        val all = items.findBySnapshotIdOrderByCreatedAt(snapshot.id!!)
        val repos =
            all
                .filter { it.kind == SourceItemKind.REPOSITORY && it.status == SourceItemStatus.LOADED && it.revision != null }
                .map {
                    val repo = it.sourceId.removePrefix(REPOSITORY)
                    AgentSourceRepo(
                        repo = repo,
                        base = it.title?.substringAfter(" @ ").orEmpty(),
                        commit = it.revision!!,
                        cloneUrl = clones.agentCloneUrlOf(repo),
                        archive = clones.of(repo) != null,
                    )
                }
        return AgentSourcesIndex(
            task = task.issueKey,
            snapshot = snapshot.number,
            status = snapshot.status,
            collectedAt = snapshot.finishedAt,
            jiraUpdatedAt = snapshot.jiraUpdatedAt,
            staleSince = snapshot.staleSince,
            items = all.filter { it.status == SourceItemStatus.LOADED }.map(::view),
            notLoaded = all.filter { it.status == SourceItemStatus.NOT_LOADED }.map(::view),
            repos = repos,
            requests =
                if (executionId == null) {
                    AgentRequestBudget(0, 0)
                } else {
                    AgentRequestBudget(
                        items.countBySnapshotIdAndExecutionId(snapshot.id!!, executionId),
                        budget(),
                        runCatching { kinds.available() }.getOrDefault(emptyList()),
                    )
                },
        )
    }

    /** A file of the snapshot, by the path its index gives; nothing outside the snapshot. */
    fun file(
        executionId: UUID,
        path: String,
    ): Path {
        val (task, snapshot) = snapshotOf(held(executionId))
        return folder.resolve(folder.of(task.issueKey, snapshot.number), path)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no file $path in snapshot ${snapshot.number}")
    }

    /** What this run may ask for — 0 when the collector's setting cannot be used. */
    fun budget(): Int = runCatching { sources.collector().requests.perExecution }.getOrDefault(0)

    internal fun view(item: SourceItem) =
        AgentSourceItem(
            id = item.sourceId,
            kind =
                item.kind.name
                    .lowercase()
                    .replace('_', '-'),
            title = item.title,
            ref = item.ref,
            path = item.path,
            revision = item.revision,
            reason = item.reason,
            problem = item.problem,
            by = item.loadedBy,
        )

    private companion object {
        const val REPOSITORY = "repository:"
    }
}
