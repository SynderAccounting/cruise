package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution

/**
 * What a task's runs say of its work outside, one rule for a query and for runs already read: a list of cards holds every
 * run of each of its tasks, and answers from them what a card would otherwise ask the database for.
 */
object ExternalRuns {
    /** The states of an external run that is still open: waiting for an agent, or taken by one. */
    val OPEN_STATES = listOf(ExecutionState.PENDING, ExecutionState.CLAIMED)

    /** Whether [run] is an external one that is still open ([OPEN_STATES]). */
    fun isOpen(run: PhaseExecution): Boolean = run.workerId == EXTERNAL_WORKER_ID && run.state in OPEN_STATES

    /** The agent that claimed the latest external run of phase [phaseKey] among [runs], newest first; null when no agent took one. */
    fun lastClaimer(
        runs: List<PhaseExecution>,
        phaseKey: String,
    ): String? =
        runs
            .firstOrNull { it.workerId == EXTERNAL_WORKER_ID && it.kind == ExecutionKind.PHASE && it.phaseKey == phaseKey && it.claimedBy != null }
            ?.claimedBy
}
