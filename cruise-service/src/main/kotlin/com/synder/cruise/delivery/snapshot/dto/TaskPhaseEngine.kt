package com.synder.cruise.delivery.snapshot.dto

/**
 * One of the task's agent phases — and `BugFix` for a task with QA — with the engine it [state]: RAN on (its latest run's,
 * [runner] and, for an agent's run, [agent], which reports no engine) or runs on NEXT (no run yet; no runner then).
 */
data class TaskPhaseEngine(
    val phase: String,
    val state: PhaseEngineState,
    val engine: String?,
    val model: String?,
    val reportedModel: String?,
    val runner: RunRunner?,
    val agent: String?,
)
