package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.dto.PhaseRunnerInfo
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Who ran each phase, read off the task's run records. The card's executor picker says who WILL run a phase; a task that
 * chose nothing follows the global setting, and the card used to call that Local while an agent did the work.
 */
class PhaseRunnersTest {
    private fun run(
        kind: ExecutionKind,
        phase: DeliveryPhase,
        worker: String = LOCAL_WORKER_ID,
        state: ExecutionState = ExecutionState.COMPLETED,
        claimedBy: String? = null,
        requiredAgent: String? = null,
        engine: String? = null,
    ) = PhaseExecution(
        taskId = UUID.randomUUID(),
        kind = kind,
        issueKey = "ACME-1",
        phaseKey = phase.name,
        workerId = worker,
        state = state,
        engineId = engine,
        claimedBy = claimedBy,
        requiredAgent = requiredAgent,
    )

    @Test
    fun `each analysis phase and Implement is named by its latest run`() {
        val runners =
            PhaseRunners.of(
                // Newest first, as the repository reads them.
                listOf(
                    run(ExecutionKind.PHASE, DeliveryPhase.IMPLEMENT, EXTERNAL_WORKER_ID, claimedBy = "Forge", requiredAgent = "Forge"),
                    run(ExecutionKind.PHASE, DeliveryPhase.PLAN, engine = EngineId.CLAUDE.id),
                    run(ExecutionKind.PHASE, DeliveryPhase.IMPLEMENT, engine = EngineId.CLAUDE.id),
                    run(ExecutionKind.PHASE, DeliveryPhase.RESEARCH, engine = EngineId.CODEX.id),
                ),
            )

        assertThat(runners.keys).containsExactly(DeliveryPhase.RESEARCH, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)
        assertThat(runners[DeliveryPhase.IMPLEMENT])
            .isEqualTo(PhaseRunnerInfo(executor = "EXTERNAL", agent = "Forge", requiredAgent = "Forge", state = "COMPLETED"))
        assertThat(runners[DeliveryPhase.PLAN]).isEqualTo(PhaseRunnerInfo(executor = "LOCAL", state = "COMPLETED", engine = EngineId.CLAUDE.id))
        assertThat(runners[DeliveryPhase.RESEARCH]?.engine).isEqualTo(EngineId.CODEX.id)
    }

    /** Queued while the task waits at Implement's approval, a round carries Implement's phase key — it is not Implement's work. */
    @Test
    fun `a round of review fixes at Implement's approval is not Implement's run`() {
        val runners =
            PhaseRunners.of(
                listOf(
                    run(ExecutionKind.REVIEW_REWORK, DeliveryPhase.IMPLEMENT, EXTERNAL_WORKER_ID, claimedBy = "Forge"),
                    run(ExecutionKind.PHASE, DeliveryPhase.IMPLEMENT, engine = EngineId.CLAUDE.id),
                ),
            )

        assertThat(runners[DeliveryPhase.IMPLEMENT]?.executor).isEqualTo("LOCAL")
    }

    @Test
    fun `Review is named by its latest round of fixes or its opening session`() {
        val runners =
            PhaseRunners.of(
                listOf(
                    run(
                        ExecutionKind.REVIEW_REWORK,
                        DeliveryPhase.REVIEW,
                        EXTERNAL_WORKER_ID,
                        state = ExecutionState.PENDING,
                        requiredAgent = "Forge",
                    ),
                    run(ExecutionKind.PHASE, DeliveryPhase.REVIEW, engine = EngineId.CLAUDE.id),
                ),
            )

        assertThat(runners[DeliveryPhase.REVIEW])
            .isEqualTo(PhaseRunnerInfo(executor = "EXTERNAL", agent = null, requiredAgent = "Forge", state = "PENDING"))
    }

    @Test
    fun `QA reworks, bug fixes and QA hand-overs name nobody`() {
        val runners =
            PhaseRunners.of(
                listOf(
                    run(ExecutionKind.QA_HANDOVER, DeliveryPhase.REVIEW, EXTERNAL_WORKER_ID, claimedBy = "Forge"),
                    run(ExecutionKind.QA_REWORK, DeliveryPhase.TESTING),
                    run(ExecutionKind.BUGFIX, DeliveryPhase.TESTING),
                    run(ExecutionKind.PHASE, DeliveryPhase.PREPARATION),
                ),
            )

        assertThat(runners).isEmpty()
    }

    @Test
    fun `a task that has run nothing names nobody`() {
        assertThat(PhaseRunners.of(emptyList())).isEmpty()
    }
}
