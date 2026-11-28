package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.service.SessionOutcome
import com.synder.cruise.delivery.service.SessionSink
import java.util.UUID

/**
 * The seam every agent session starts through. Local today; a
 * RemotePhaseExecutor can slot in behind the same interface. Both methods mirror
 * [AgentSessionManager]'s two entry points and preserve their contracts exactly:
 * [startForTask]'s onComplete fires on success only; [startWithSink]'s onDone fires on every
 * terminal outcome and its cleanup exactly once on every terminal path. In both methods the run
 * record is closed before any caller-supplied cleanup runs, so a cleanup can rely on the
 * record's terminal state.
 */
interface PhaseExecutor {
    fun startForTask(
        spec: ExecutionSpec,
        onComplete: ((UUID, Boolean) -> Unit)? = null,
    ): Boolean

    fun startWithSink(
        spec: ExecutionSpec,
        sink: SessionSink,
        cleanup: ((SessionOutcome) -> Unit)? = null,
        onDone: ((UUID, Boolean) -> Unit)? = null,
    ): Boolean
}
