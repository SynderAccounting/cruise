package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.dto.PhaseRunnerInfo
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID

/**
 * Who ran each phase of a task, read off its run records — a session on this server is recorded as much as an agent's
 * run — for the card's phase strip. The card's executor picker says who WILL run a phase; this says who did, which is not
 * always the same: a task that chose nothing follows the global setting, and the card used to call that Local while an
 * agent did the work.
 *
 * Research, Design, Plan and Implement: the latest run of the phase itself. A round of review fixes queued while the task
 * waits at Implement's approval carries Implement's phase key, but it is not Implement's work and does not count as it.
 * Review: the latest of its opening session and its rounds of fixes. The QA phases are not here — what runs there, a QA
 * agent's verdict or a hand-over, is shown on its own.
 */
object PhaseRunners {
    private val PHASE_RUNS = PhaseGroup.ANALYSIS.phases + DeliveryPhase.IMPLEMENT

    private val REVIEW_RUNS = setOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK)

    /** [runs] newest first, as the repository reads them; a phase that has not run is absent. In phase order. */
    fun of(runs: List<PhaseExecution>): Map<DeliveryPhase, PhaseRunnerInfo> {
        val latest = linkedMapOf<DeliveryPhase, PhaseExecution>()
        for (phase in PHASE_RUNS) {
            runs.firstOrNull { it.kind == ExecutionKind.PHASE && it.phaseKey == phase.name }?.let { latest[phase] = it }
        }
        runs
            .firstOrNull { it.kind in REVIEW_RUNS && it.phaseKey == DeliveryPhase.REVIEW.name }
            ?.let { latest[DeliveryPhase.REVIEW] = it }
        return latest.mapValues { (_, run) -> runnerOf(run) }
    }

    private fun runnerOf(run: PhaseExecution): PhaseRunnerInfo {
        val external = run.workerId == EXTERNAL_WORKER_ID
        return PhaseRunnerInfo(
            executor = if (external) "EXTERNAL" else "LOCAL",
            agent = run.claimedBy.takeIf { external },
            requiredAgent = run.requiredAgent.takeIf { external },
            state = run.state.name,
            engine = run.engineId.takeIf { !external },
        )
    }
}
