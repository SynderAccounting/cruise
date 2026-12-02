package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.SessionLaunch
import com.synder.cruise.delivery.service.SessionOutcome
import com.synder.cruise.delivery.service.SessionSink
import com.synder.cruise.delivery.snapshot.RunFacts
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** The worker id of every run this process executes itself. */
const val LOCAL_WORKER_ID = "local"

/**
 * Today's launch path plus the run record. The record is opened BEFORE the session starts (an
 * instant-exit process fires its cleanup before start() even returns — the row must already be
 * there to close), and deleted when the session manager refuses to start (busy slot, missing
 * key, missing workdir): a run that never ran is not history. The terminal state is written
 * from the session's cleanup hook — the one callback [AgentSessionManager] guarantees exactly
 * once on every terminal path, including watchdog aborts.
 *
 * The engine is resolved once, here — the one the run's task keeps — and the record is stamped with the choice the session
 * then runs on ([SessionLaunch]).
 */
@Component
class LocalPhaseExecutor(
    private val agentSessionManager: AgentSessionManager,
    private val executionRepository: PhaseExecutionRepository,
    private val engineSelector: EngineSelector,
    /** Keeps each run's prompt; null only in tests that build this by hand. */
    private val sessionPrompts: SessionPrompts? = null,
    /**
     * The task's settings snapshot each run is stamped with — version 1 written first for a task already under way; null
     * only in tests that build this by hand.
     */
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService? = null,
    /** What each run's record says it ran on besides its engine ([RunFacts]); null only in tests that build this by hand. */
    private val runFacts: RunFacts? = null,
) : PhaseExecutor {
    override fun startForTask(
        spec: ExecutionSpec,
        onComplete: ((UUID, Boolean) -> Unit)?,
    ): Boolean {
        val choice = choiceFor(spec)
        val record = openRecord(spec, choice)
        val started =
            try {
                agentSessionManager.startSession(
                    spec.taskId,
                    spec.prompt,
                    spec.workingDir,
                    spec.phaseKey,
                    cleanup = { outcome -> closeRecord(record, outcome) },
                    reserved = spec.reserved,
                    readDirs = spec.readDirs,
                    // What a side session's task gets back when Claude's limit ends the run, instead of failing.
                    returnStatus = spec.returnStatus,
                    onComplete = onComplete,
                    pinned = pin(choice, record, spec),
                )
            } catch (e: Exception) {
                discardRecord(record)
                throw e
            }
        if (!started) discardRecord(record)
        return started
    }

    override fun startWithSink(
        spec: ExecutionSpec,
        sink: SessionSink,
        cleanup: ((SessionOutcome) -> Unit)?,
        onDone: ((UUID, Boolean) -> Unit)?,
    ): Boolean {
        val choice = choiceFor(spec)
        val record = openRecord(spec, choice)
        val closing: (SessionOutcome) -> Unit = { outcome ->
            closeRecord(record, outcome)
            cleanup?.invoke(outcome)
        }
        val pinned = pin(choice, record, spec)
        val started =
            try {
                if (spec.readOnly) {
                    agentSessionManager.startReadOnlySessionWithSink(
                        sink,
                        spec.prompt,
                        spec.phaseKey,
                        spec.readDirs,
                        cleanup = closing,
                        onDone = onDone,
                        pinned = pinned,
                    )
                } else {
                    agentSessionManager.startSessionWithSink(
                        sink,
                        spec.prompt,
                        spec.phaseKey,
                        cleanup = closing,
                        readDirs = spec.readDirs,
                        onDone = onDone,
                        pinned = pinned,
                    )
                }
            } catch (e: Exception) {
                discardRecord(record)
                throw e
            }
        if (!started) discardRecord(record)
        return started
    }

    /**
     * [choice] for the launch of [record]'s session with the mapping [spec]'s prompt was written with, and — the record's facts
     * being kept — who keeps the model its CLI reports.
     */
    private fun pin(
        choice: EngineChoice,
        record: PhaseExecution,
        spec: ExecutionSpec,
    ): SessionLaunch {
        val facts = runFacts ?: return SessionLaunch(choice, spec.skills)
        val id = record.id ?: return SessionLaunch(choice, spec.skills)
        return SessionLaunch(choice, spec.skills) { model -> facts.reportedModel(id, model) }
    }

    /**
     * The engine [spec]'s session runs on — the one its task keeps ([EngineSelector.resolve]): a read-only run's own choice
     * ([AgentSessionManager.readOnlyChoice]), else the phase's.
     */
    private fun choiceFor(spec: ExecutionSpec): EngineChoice =
        if (spec.readOnly) {
            agentSessionManager.readOnlyChoice(spec.taskId, spec.phaseKey)
        } else {
            engineSelector.resolve(spec.taskId, spec.phaseKey)
        }

    private fun openRecord(
        spec: ExecutionSpec,
        choice: EngineChoice,
    ): PhaseExecution {
        val attempt =
            executionRepository.countByTaskIdAndKindAndPhaseKeyAndRepo(spec.taskId, spec.kind, spec.phaseKey, spec.repo) + 1
        // Never fails the run: a snapshot that could not be written leaves the run without a version.
        val snapshot = taskSettingsSnapshotsService?.ensureSnapshot(spec.taskId)
        val record =
            executionRepository.save(
                PhaseExecution(
                    taskId = spec.taskId,
                    bugFixId = spec.bugFixId,
                    kind = spec.kind,
                    issueKey = spec.issueKey,
                    repo = spec.repo,
                    branch = spec.branch,
                    phaseKey = spec.phaseKey,
                    attempt = attempt.toInt(),
                    workerId = LOCAL_WORKER_ID,
                    state = ExecutionState.RUNNING,
                    engineId = choice.engine.id,
                    model = choice.model,
                    authMethod = choice.authMethod.name,
                    startedAt = Instant.now(),
                    returnStatus = spec.returnStatus,
                    settingsVersion = snapshot?.version,
                    runFacts = runFacts?.forLocalRun(snapshot, spec.readOnly, choice),
                ),
            )
        // Kept with the run, before the session starts: a run that is refused discards its record, and the prompt with it.
        sessionPrompts?.record(record, spec)
        return record
    }

    private fun closeRecord(
        record: PhaseExecution,
        outcome: SessionOutcome,
    ) {
        try {
            record.state =
                when (outcome) {
                    SessionOutcome.SUCCESS -> ExecutionState.COMPLETED
                    SessionOutcome.FAILURE -> ExecutionState.FAILED
                    SessionOutcome.ABORTED -> ExecutionState.ABANDONED
                }
            record.finishedAt = Instant.now()
            executionRepository.save(record)
        } catch (e: Exception) {
            // Must swallow: a record-save failure must not rob the caller's chained cleanup (worktree/scratch teardown).
            logger.warn { "phase-execution: failed to close record for ${record.issueKey}: ${e.message}" }
        }
    }

    private fun discardRecord(record: PhaseExecution) {
        try {
            executionRepository.delete(record)
        } catch (e: Exception) {
            logger.warn { "phase-execution: failed to discard record for ${record.issueKey}: ${e.message}" }
        }
    }
}
