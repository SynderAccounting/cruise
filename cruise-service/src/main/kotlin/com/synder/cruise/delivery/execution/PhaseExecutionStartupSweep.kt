package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import java.time.Instant
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** The error the sweep leaves on a run that went down with the portal — how recovery tells a crash loop. */
const val ORPHANED_BY_RESTART = "orphaned by a server restart"

/**
 * A session's cleanup hook never fires when the JVM dies with it, so its run record stays
 * RUNNING. At boot [AgentSessionManager] holds no sessions, so every RUNNING record is provably
 * dead — abandon them BEFORE the reconcilers (Order 10/20) resume work and open fresh records.
 */
@Component
class PhaseExecutionStartupSweep(
    private val executionRepository: PhaseExecutionRepository,
) {
    fun sweepOrphanedExecutions() {
        val orphans = executionRepository.findByState(ExecutionState.RUNNING)
        if (orphans.isEmpty()) return
        val now = Instant.now()
        orphans.forEach {
            it.state = ExecutionState.ABANDONED
            it.error = ORPHANED_BY_RESTART
            it.finishedAt = now
        }
        executionRepository.saveAll(orphans)
        logger.info { "phase-executions: abandoned ${orphans.size} record(s) orphaned by the restart" }
    }
}
