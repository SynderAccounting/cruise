package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.delivery.execution.ORPHANED_BY_RESTART
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.repository.failRunning
import java.util.UUID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component

/**
 * What recovery — the startup reconciler and the idle watchdog — does with a task left RUNNING by a side session: a run on
 * the task that is not its phase's own work. A PR comment round, a CI fix, the review summary, a merge of the base branch
 * and a QA rework borrow the task's status while they run; lost to a restart, or aborted for silence, one gives that
 * status back — what its own end would have done — instead of the phase being run again in its place, which reran
 * REVIEW's opening session for a silent comment round and could only fail a QA phase.
 *
 * What started the work starts it again while it is still needed: the review monitor (the comments are still unhandled,
 * the build still red, the summary still missing) and the Merge conflicts and QA rework buttons.
 */
@Component
class SideSessionRecovery(
    private val executions: PhaseExecutionRepository,
    private val agentSessionManager: AgentSessionManager,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val phaseTimeline: PhaseTimeline,
    private val handovers: JiraHandoverRepository,
) {
    /**
     * The side session [task] was last running, and the status it goes back to — or null when what it last ran here was
     * its phase's own work, which the caller recovers as it always did. The latest local run among the task's own kinds
     * decides: a bug fix's run carries the parent task's id and runs beside it. A side session of an earlier phase is no
     * answer for this one. A QA phase runs no session of its own, so whatever left it RUNNING was a side session.
     */
    fun lostSideSession(task: DeliveryTask): SideSessionLoss? {
        val latest = executions.findFirstByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(task.id!!, LOCAL_WORKER_ID, TASK_KINDS)
        val side = latest?.takeIf { it.kind in SIDE_KINDS && it.phaseKey == task.phase.name }
        return when {
            side != null -> SideSessionLoss(side.returnStatus?.takeIf { it != PhaseStatus.RUNNING } ?: PhaseStatus.WAITING_APPROVAL, side)
            task.phase.isQaPhase -> SideSessionLoss(PhaseStatus.WAITING_APPROVAL, null)
            else -> null
        }
    }

    /**
     * How many of [task]'s latest local runs in its current phase went down with the portal one after another — the restart
     * sweep abandoned them — newest first, looking at no more than [upTo]. A run that ended any other way, or belongs to
     * another phase, ends the row. A row that long is a crash loop: the session takes the portal down, whatever started it
     * starts it again, and the portal goes down again.
     */
    fun lostToRestartsInARow(
        task: DeliveryTask,
        upTo: Int,
    ): Int =
        executions
            .findByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(task.id!!, LOCAL_WORKER_ID, TASK_KINDS, PageRequest.of(0, upTo.coerceAtLeast(1)))
            .takeWhile { it.phaseKey == task.phase.name && it.state == ExecutionState.ABANDONED && it.error == ORPHANED_BY_RESTART }
            .size

    /**
     * Gives task [taskId] back the status [loss] borrowed, stops the phase's clock as a session's end does, applies
     * [alsoOnTask] in the same write and appends [line] — on the task as it is now, and only while it is still RUNNING in
     * [phase] with no start of it being prepared and nothing holding its slot: whatever took the task meanwhile stands.
     * True when it was put back.
     */
    fun putBack(
        taskId: UUID,
        phase: DeliveryPhase,
        loss: SideSessionLoss,
        line: String,
        alsoOnTask: (DeliveryTask) -> Unit = {},
    ): Boolean {
        val putBack =
            taskWriter.update(taskId) { fresh ->
                if (fresh.phase != phase ||
                    fresh.phaseStatus != PhaseStatus.RUNNING ||
                    fresh.startRequestedAt != null ||
                    agentSessionManager.isBusy(taskId)
                ) {
                    return@update false
                }
                fresh.phaseStatus = loss.returnTo
                phaseTimeline.stampCompleted(fresh)
                // A lost hand-over wrote nothing: its attempt is over, and the card says so instead of "handing over" for good.
                handovers.failRunning(taskId, "the hand-over session was lost — the portal restarted or the session went silent")
                alsoOnTask(fresh)
                true
            } == true
        if (putBack) taskLog.append(taskId, line)
        return putBack
    }

    private companion object {
        val TASK_KINDS = listOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER)
        val SIDE_KINDS = setOf(ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER)
    }
}
