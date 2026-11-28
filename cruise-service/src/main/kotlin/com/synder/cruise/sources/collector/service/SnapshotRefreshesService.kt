package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import java.time.Instant
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

/**
 * A fresh snapshot of a task's sources, asked for by the external agent working on it — the people's Refresh, for an agent:
 * a run that knows Jira changed (`staleSince`, or an answer it was waiting for) reads the task again instead of working
 * from what the portal collected before. One collection a task at a time, as for everyone: an ask while one is being
 * collected gets that one, and costs nothing. A run may ask for `sources.collector.requests.refreshesPerRun` of them (2 when
 * the setting leaves it out) — each is a whole collection, attachments and renders included, and an agent stuck in a loop
 * must not keep the collector busy. The agent then waits on [stateForRun] / [stateForQa] for the number it was given.
 */
@Service
class SnapshotRefreshesService(
    private val agentSourcesService: AgentSourcesService,
    private val sourceCollectorService: SourceCollectorService,
    private val snapshots: SourceSnapshotRepository,
    private val tasks: DeliveryTaskRepository,
) {
    /** For the run [executionId], held by the agent calling. */
    fun forRun(executionId: UUID): ResponseEntity<AgentSnapshotState> {
        val execution = agentSourcesService.held(executionId)
        // Attempts are counted per repository: two review rounds open at once on two repositories are two runs.
        val by = "${execution.claimedBy ?: "agent"} · ${execution.phaseKey} #${execution.attempt}" + (execution.repo?.let { " · $it" } ?: "")
        return refresh(taskOf(execution), by, execution.startedAt ?: Instant.EPOCH, "this run")
    }

    /**
     * For the QA agent calling, on task [taskId] in a QA phase it serves — counted for that phase as it runs now: from its
     * start on the clock, or from the agent's own deploy when that came later. A task handed over to people is not its to
     * refresh.
     */
    fun forQa(taskId: UUID): ResponseEntity<AgentSnapshotState> {
        val task = agentSourcesService.qaTask(taskId)
        if (task.qaHandedOverAt != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} was handed over to people — its sources are theirs to refresh")
        }
        val agent = SecurityContextHolder.getContext().authentication?.name ?: "agent"
        val since =
            listOfNotNull(task.qaAgentTakenAt, task.phaseTimings.find { it.phase == task.phase }?.startedAt).maxOrNull() ?: Instant.EPOCH
        return refresh(task, "$agent · ${task.phase.name}", since, "this QA agent")
    }

    /** Snapshot [number] of the task the run [executionId] works on. */
    fun stateForRun(
        executionId: UUID,
        number: Int,
    ): AgentSnapshotState = stateOf(taskOf(agentSourcesService.held(executionId)), number)

    /** Snapshot [number] of task [taskId], for the QA agent calling. */
    fun stateForQa(
        taskId: UUID,
        number: Int,
    ): AgentSnapshotState = stateOf(agentSourcesService.qaTask(taskId), number)

    private fun refresh(
        task: DeliveryTask,
        by: String,
        since: Instant,
        subject: String,
    ): ResponseEntity<AgentSnapshotState> {
        val taskId = task.id!!
        snapshots.findFirstByTaskIdAndStatusIn(taskId, SnapshotStatus.ACTIVE)?.let { return ResponseEntity.ok(AgentSnapshotState.of(it)) }
        // Off says off, whatever the run has asked for so far — as the people's Refresh answers.
        val config =
            sourceCollectorService.config()?.takeIf { it.enabled } ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, COLLECTOR_OFF)
        val cap = config.requests.refreshes
        val used = snapshots.countByTaskIdAndTriggerAndRequestedByAndQueuedAtAfter(taskId, SnapshotTrigger.AGENT, by, since)
        if (used >= cap) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "$subject asked for $used fresh snapshot(s), the most one may ($cap)")
        }
        val snapshot =
            sourceCollectorService.request(task, SnapshotTrigger.AGENT, by)
                ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, COLLECTOR_OFF)
        // The collector answers the one another ask queued a moment before this one: that one is not this run's.
        val queuedHere = snapshot.trigger == SnapshotTrigger.AGENT && snapshot.requestedBy == by && snapshot.status == SnapshotStatus.QUEUED
        return ResponseEntity.status(if (queuedHere) HttpStatus.ACCEPTED else HttpStatus.OK).body(AgentSnapshotState.of(snapshot))
    }

    private fun stateOf(
        task: DeliveryTask,
        number: Int,
    ): AgentSnapshotState =
        snapshots.findByTaskIdAndNumber(task.id!!, number)?.let(AgentSnapshotState::of)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no snapshot $number")

    private fun taskOf(execution: PhaseExecution): DeliveryTask =
        execution.taskId?.let { tasks.findById(it).orElse(null) }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "the execution's task no longer exists")

    companion object {
        /** The people's Refresh says the same. */
        const val COLLECTOR_OFF =
            "The source collector is off — the platform's administrator switches it on under Settings → Server → Sources " +
                "(sources.collector: enabled)"
    }
}
