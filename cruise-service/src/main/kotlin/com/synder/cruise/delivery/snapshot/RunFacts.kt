package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionTimeLimit
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a run's record says it ran on besides its engine (`phase_executions.run_facts`):
 * - `drift`: the task-scoped settings whose value at the launch was not the one its snapshot version recorded, each with its
 *   value then — worked out when a local run is opened, and when an external one is claimed, which is when its work order
 *   reads its settings; left out for a run with no snapshot version. A setting the task keeps never drifts: the run runs on
 *   the kept value;
 * - a local run's `sessionMaxMinutes` (0: no limit), `sandbox`, and `github` — whose token its GitHub work uses, `OWNER`
 *   or `PORTAL`, left out for a run that may only read and gets none;
 * - `reportedModel`: the model its CLI said it runs on, added once the CLI has said it.
 *
 * Every fact is a record of the run, never a condition of it: a failure is logged, and the run goes on without it.
 */
@Component
class RunFacts(
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService,
    private val settings: DeliverySettingsResolver,
    private val runs: AgentRuns,
    private val executions: PhaseExecutionRepository,
    private val mapper: ObjectMapper,
    private val own: OwnTransaction,
) {
    /**
     * A local run's facts as it is opened, as the JSON its record is written with: its drift from [snapshot], and the launch
     * facts of a session on [choice] — [readOnly]: one that may only read. Null when they could not be worked out.
     */
    fun forLocalRun(
        snapshot: TaskSettingsSnapshot?,
        readOnly: Boolean,
        choice: EngineChoice,
    ): String? =
        try {
            val facts =
                listOfNotNull(
                    snapshot?.let { "drift" to driftJson(it) },
                    "sessionMaxMinutes" to SessionTimeLimit.minutes(settings),
                    // A read-only run of an engine whose CLI cannot read only by itself goes into the sandbox, switch or not.
                    "sandbox" to (runs.sandboxed() || (readOnly && !choice.engine.supportsReadOnly)),
                    if (readOnly) null else "github" to if (TaskGitHubIdentityService.currentTokenOwner() != null) OWNER else PORTAL,
                ).toMap()
            mapper.writeValueAsString(facts)
        } catch (e: Exception) {
            logger.warn { "run-facts: the facts of a local run were not worked out: ${e.message}" }
            null
        }

    /**
     * An external run being claimed: its drift from the snapshot version it was queued under, added to its record once the
     * claim has committed, in a transaction of its own ([OwnTransaction]) — so a failure here never rolls the claim back.
     */
    fun atClaim(execution: PhaseExecution) {
        val taskId = execution.taskId ?: return
        val version = execution.settingsVersion ?: return
        val id = execution.id ?: return
        own.afterCommit("run-facts: the drift of ${execution.issueKey}'s ${execution.phaseKey} run at its claim was not kept") {
            own.now {
                val snapshot = taskSettingsSnapshotsService.version(taskId, version) ?: return@now null
                executions.mergeRunFacts(id, mapper.writeValueAsString(mapOf("drift" to driftJson(snapshot))))
            }
        }
    }

    /** The model [executionId]'s CLI reported, added to its record. */
    fun reportedModel(
        executionId: UUID,
        model: String,
    ) {
        try {
            executions.mergeRunFacts(executionId, mapper.writeValueAsString(mapOf("reportedModel" to model)))
        } catch (e: Exception) {
            logger.warn { "run-facts: the model run $executionId reported was not kept: ${e.message}" }
        }
    }

    private fun driftJson(snapshot: TaskSettingsSnapshot): Map<String, Map<String, Any?>> =
        taskSettingsSnapshotsService.drift(snapshot).mapValues { (_, value) -> value.toJson() }

    companion object {
        /** The run's GitHub work uses its task owner's token: the one they saved for the task's project. */
        const val OWNER = "OWNER"

        /** The run's GitHub work uses the portal's own token. */
        const val PORTAL = "PORTAL"
    }
}
