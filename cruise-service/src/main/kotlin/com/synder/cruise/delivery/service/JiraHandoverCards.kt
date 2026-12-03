package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.JiraHandoverInfo
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The QA hand-over each card of a list shows, as [JiraHandoverService.cardInfo] answers it for one card: the latest attempt
 * of every task in the phase a hand-over leaves is read in one statement for the whole list, and whether anything ran on a
 * task since its attempt failed is read off the runs the list already holds.
 */
@Component
class JiraHandoverCards(
    private val handovers: JiraHandoverRepository,
) {
    /** The hand-over each card of [tasks] shows, by the task's id — none for a card that shows none; [runsOf] answers a task's runs. */
    fun of(
        tasks: List<DeliveryTask>,
        runsOf: (DeliveryTask) -> List<PhaseExecution>,
    ): Map<UUID, JiraHandoverInfo> {
        val asking = tasks.filter { it.id != null && mayShow(it) }
        if (asking.isEmpty()) return emptyMap()
        val latest = handovers.findLatestByTaskIdIn(asking.map { it.id!! }).associateBy { it.taskId }
        return asking
            .mapNotNull { task ->
                val runs = runsOf(task)
                shown(task, latest[task.id]) { since -> runs.any { it.kind != ExecutionKind.QA_HANDOVER && it.createdAt?.isAfter(since) == true } }
                    ?.let { task.id!! to it }
            }.toMap()
    }

    companion object {
        /** Whether [task]'s card may show a hand-over at all: in the phase a hand-over leaves, RUNNING or WAITING_APPROVAL. */
        fun mayShow(task: DeliveryTask): Boolean =
            task.phase == JiraHandoverService.handoverPhase(task) &&
                (task.phaseStatus == PhaseStatus.RUNNING || task.phaseStatus == PhaseStatus.WAITING_APPROVAL)

        /**
         * What [task]'s card shows of [last], its latest attempt: one under way while the phase runs, or one that failed while the
         * phase waits and nothing but a hand-over has run on the task since — [ranSince] answers whether anything did after an
         * instant. Nothing for an attempt of another phase, or one that wrote its fields.
         */
        fun shown(
            task: DeliveryTask,
            last: JiraHandover?,
            ranSince: (Instant) -> Boolean,
        ): JiraHandoverInfo? {
            if (last == null || last.phase != task.phase) return null
            val shown =
                when (last.state) {
                    JiraHandoverState.RUNNING -> task.phaseStatus == PhaseStatus.RUNNING
                    JiraHandoverState.FAILED -> task.phaseStatus == PhaseStatus.WAITING_APPROVAL && !ranSince(last.finishedAt ?: last.startedAt)
                    JiraHandoverState.WRITTEN -> false
                }
            if (!shown) return null
            return JiraHandoverInfo(last.state, last.error, last.startedAt, last.finishedAt, qaSkipped = !JiraHandoverService.qaFollows(task))
        }
    }
}
