package com.synder.cruise.delivery.snapshot.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.delivery.execution.SessionPrompts
import com.synder.cruise.delivery.execution.repository.SessionPromptRepository
import com.synder.cruise.delivery.external.service.ExecutorChoice
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.dto.PromptLevel
import com.synder.cruise.delivery.prompts.service.PromptTemplateService
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.TaskActionPermission
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskOwnership
import com.synder.cruise.delivery.snapshot.ModelsByPhaseValue
import com.synder.cruise.delivery.snapshot.TaskScopedSettings
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.dto.PhaseEngineState
import com.synder.cruise.delivery.snapshot.dto.RunRunner
import com.synder.cruise.delivery.snapshot.dto.TaskPhaseEngine
import com.synder.cruise.delivery.snapshot.dto.TaskPromptEntry
import com.synder.cruise.delivery.snapshot.dto.TaskSessionResponse
import com.synder.cruise.delivery.snapshot.dto.TaskSettingEntry
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsEdit
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsResponse
import com.synder.cruise.delivery.snapshot.dto.TaskSnapshotHead
import com.synder.cruise.security.Caller
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The task's Settings tab: the settings it runs on ([settings]) and every run it made ([sessions]) — whoever sees the task
 * sees them, as its prompts: the task, its snapshot and its runs are all its project's rows, so a task of another project is
 * not found. No value is a secret (TaskScopedSettingsTest), and no prompt's text is here. And what it changes, its owner's
 * or a manager's to press: the project's settings taken into the task ([useProject]), and what the task keeps changed for it
 * alone, or taken from its project item by item ([edit]).
 */
@Service
class TaskSettingsViewService(
    private val tasks: DeliveryTaskRepository,
    private val executions: PhaseExecutionRepository,
    private val prompts: SessionPromptRepository,
    private val sessionPrompts: SessionPrompts,
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService,
    private val engineSelector: EngineSelector,
    private val templates: PromptTemplateSource,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val qa: QaFeature,
    private val modelsByPhase: ModelsByPhaseValue,
    private val mapper: ObjectMapper,
    /** Who the task's owner is now ([TaskGitHubIdentityService.ownerOf]): they read its prompts; null only in hand-built tests. */
    private val taskGitHubIdentityService: TaskGitHubIdentityService? = null,
) {
    /**
     * What task [taskId] runs on: each task-scoped setting and prompt key — what its next session uses, what its snapshot
     * recorded, the project's now — and its phases' engines. The engine and model of each phase and the prompt templates are
     * kept at the snapshot's version: their `next` is what the task keeps, and the rest follow the project.
     */
    fun settings(taskId: UUID): TaskSettingsResponse {
        val task = tasks.findById(taskId).orElse(null) ?: throw NotFoundException("Delivery task not found: $taskId")
        val current = taskSettingsSnapshotsService.current(taskId)
        val live = taskSettingsSnapshotsService.live()
        val recorded = current?.let(taskSettingsSnapshotsService::valuesOf).orEmpty()
        val livePrompts = taskSettingsSnapshotsService.livePrompts(task.projectId)
        val recordedPrompts = current?.let(taskSettingsSnapshotsService::promptsOf).orEmpty()
        // What the task's next session is rendered with: the templates it keeps, the project's for a task with no snapshot.
        val nextPrompts = if (current == null) null else templates.forTask(task)
        val entries =
            TaskScopedSettings.entries.map { setting ->
                val backend = live.getValue(setting.key)
                // What the task keeps, it runs on: the snapshot's value.
                val keptValue = if (setting.kept) recorded[setting.key] else null
                TaskSettingEntry(
                    key = setting.key,
                    group = setting.group,
                    next = keptValue ?: backend,
                    snapshot = recorded[setting.key],
                    backend = backend,
                    kept = keptValue != null,
                    setForTask = keptValue?.from == SettingSource.TASK,
                )
            }
        val prompts =
            PromptKey.entries.map { key ->
                val backend = livePrompts.getValue(key.name)
                val next = nextPrompts?.let { TemplateUse.of(it[key]) } ?: backend
                TaskPromptEntry(
                    key.name,
                    next = next,
                    snapshot = recordedPrompts[key.name],
                    backend = backend,
                    kept = nextPrompts != null,
                    // A text written for the task alone is a change made for it, as a value of its own is.
                    setForTask = nextPrompts != null && recordedPrompts[key.name]?.source == PromptSource.TASK,
                )
            }
        val runs = executions.countRunsBySettingsVersion(taskId).associate { it.version to it.runs.toInt() }
        // Somebody with no project role changes nothing here, even of a task that is theirs.
        val mayDecide = current != null && TaskOwnership.mayDecide(task) && TaskActionPermission.callerRefusal(null) == null
        return TaskSettingsResponse(
            snapshot = current?.let { headOf(it, runs) },
            entries = entries,
            prompts = prompts,
            phases = phases(task, executions.findByTaskIdOrderByCreatedAtDesc(taskId)),
            versions = taskSettingsSnapshotsService.versions(taskId).map { headOf(it, runs) },
            canUseProject = mayDecide,
            canEdit = mayDecide,
            canEditPrompts = PromptTemplateService.mayEdit(PromptLevel.PROJECT),
            canReadPrompts =
                PromptTemplateService.mayEdit(PromptLevel.PROJECT) ||
                    TaskOwnership.mayDecide(task, taskGitHubIdentityService?.ownerOf(task) ?: task.operatorEmail ?: task.assigneeEmail),
            // What is set for the task alone is a change made for it, not a difference from the project.
            projectDiffers =
                entries.any { it.kept && !it.setForTask && !it.next.sameAs(it.backend) } ||
                    prompts.any { it.kept && !it.setForTask && it.next != it.backend },
        )
    }

    /**
     * "Use {Project}'s settings": the project's current settings taken into task [taskId] as its next snapshot version
     * ([TaskSettingsSnapshotsService.useProject]) — from its next session on — answered as [settings] answers. The task's owner's,
     * a manager's or the project's manager's to press ([TaskOwnership]): 403 for anyone else; 409 for a task that has not
     * started, which takes the project's settings when it does. Nothing changed since the current version: no new one.
     */
    fun useProject(taskId: UUID): TaskSettingsResponse {
        val task = tasks.findById(taskId).orElse(null) ?: throw NotFoundException("Delivery task not found: $taskId")
        TaskOwnership.require(task, "take the project's settings into it")
        val before = taskSettingsSnapshotsService.current(taskId)?.version
        val after = taskSettingsSnapshotsService.useProject(task, Caller.email())
        AuditNote.set(
            if (after.version == before) {
                "${task.issueKey}: nothing of its project's settings differs from its settings v${after.version}"
            } else {
                "${task.issueKey}: took its project's settings as v${after.version} (changed: ${changedOf(after).joinToString(", ")})"
            },
        )
        return settings(taskId)
    }

    /**
     * What task [taskId] keeps, changed for it alone ([TaskSettingsSnapshotsService.edit]) — its own engine and model of each phase,
     * one item or more taken from its project — as its next snapshot version, from its next session on; answered as
     * [settings] answers. The task's owner's, a manager's or the project's manager's ([TaskOwnership]): 403 for anyone else.
     * 400 for a request that asks for nothing, names a key the task does not keep, gives the Model per phase as both the task's
     * own and the project's, or gives one the engine choice cannot read ([ModelsByPhaseValue]); 409 for a task that has not
     * started, and when [TaskSettingsEdit.baseVersion] is no longer its current version. Nothing changed: no new version.
     */
    fun edit(
        taskId: UUID,
        edit: TaskSettingsEdit,
    ): TaskSettingsResponse {
        val task = tasks.findById(taskId).orElse(null) ?: throw NotFoundException("Delivery task not found: $taskId")
        TaskOwnership.require(task, "change its settings")
        val base = requireNotNull(edit.baseVersion) { "baseVersion is required: the settings version the change is made over" }
        val take = edit.useProject.orEmpty().distinct()
        require(edit.modelsByPhase != null || take.isNotEmpty()) { "Nothing to change: give modelsByPhase, useProject or both" }
        take.firstOrNull { it !in TaskSettingsSnapshotsService.KEPT_KEYS }?.let { unknown ->
            throw IllegalArgumentException(
                "\"$unknown\" is not something a task keeps — expected one of ${TaskSettingsSnapshotsService.KEPT_KEYS.joinToString(", ")}",
            )
        }
        require(edit.modelsByPhase == null || DeliverySettingKeys.MODELS_BY_PHASE !in take) {
            "${DeliverySettingKeys.MODELS_BY_PHASE} is either the task's own (modelsByPhase) or the project's (useProject), not both"
        }
        val models = edit.modelsByPhase?.let(modelsByPhase::check)
        val after = taskSettingsSnapshotsService.edit(task, Caller.email(), base, models, take)
        AuditNote.set(
            if (after.version == base) {
                "${task.issueKey}: nothing changed — its settings stay v${after.version}"
            } else {
                "${task.issueKey}: v${after.version} (changed: ${changedOf(after).joinToString(", ")})"
            },
        )
        return settings(taskId)
    }

    fun sessions(taskId: UUID): List<TaskSessionResponse> {
        if (!tasks.existsById(taskId)) throw NotFoundException("Delivery task not found: $taskId")
        val runs = executions.findByTaskIdOrderByCreatedAtDesc(taskId)
        if (runs.isEmpty()) return emptyList()
        val kept = prompts.findByExecutionIdIn(runs.mapNotNull { it.id }).associate { it.executionId to it.templates }
        return runs
            .sortedByDescending { it.startedAt ?: it.createdAt }
            .map { run ->
                val facts = factsOf(run)
                val local = run.workerId == LOCAL_WORKER_ID
                TaskSessionResponse(
                    executionId = run.id!!,
                    phase = run.phaseKey,
                    kind = run.kind.name,
                    repo = run.repo,
                    state = run.state.name,
                    startedAt = run.startedAt,
                    finishedAt = run.finishedAt,
                    runner = if (local) RunRunner.LOCAL else RunRunner.EXTERNAL,
                    agent = if (local) null else run.claimedBy ?: run.requiredAgent,
                    engine = run.engineId,
                    model = run.model,
                    reportedModel = reportedModelOf(facts),
                    authMethod = run.authMethod,
                    settingsVersion = run.settingsVersion,
                    drift =
                        facts
                            ?.path("drift")
                            ?.fieldNames()
                            ?.asSequence()
                            ?.toList()
                            .orEmpty(),
                    promptKept = run.id in kept,
                    templates = kept[run.id]?.let(sessionPrompts::templatesOf).orEmpty(),
                )
            }
    }

    /**
     * The task's agent phases (RESEARCH…REVIEW) it has not skipped, and `BugFix` for a task with QA: RAN with what the latest
     * run of each ran on — of the phase's own runs, of the bug fixes' for `BugFix` — or NEXT with what a run would run on
     * now. A phase the task passed with no run on record shows neither, and is left out. A phase an agent will run is NEXT
     * on that agent ([PhaseExecutorPolicyService]) — REVIEW on the one that ran IMPLEMENT — with no engine of this server.
     */
    private fun phases(
        task: DeliveryTask,
        runs: List<PhaseExecution>,
    ): List<TaskPhaseEngine> {
        val phases = task.phasesList().filter { it in AGENT_PHASES }
        val implementAgent =
            runs
                .firstOrNull { it.kind == ExecutionKind.PHASE && it.phaseKey == DeliveryPhase.IMPLEMENT.name && it.workerId != LOCAL_WORKER_ID }
                ?.claimedBy
        val agentPhases =
            phases.mapNotNull { phase ->
                val latest = runs.firstOrNull { it.kind == ExecutionKind.PHASE && it.phaseKey == phase.name }
                when {
                    latest != null -> ran(phase.name, latest)
                    phase.ordinal >= task.phase.ordinal -> {
                        val executor =
                            if (phase ==
                                DeliveryPhase.REVIEW
                            ) {
                                phaseExecutorPolicyService.reviewReworkExecutor(task, implementAgent)
                            } else {
                                phaseExecutorPolicyService.resolve(task, phase)
                            }
                        next(task, phase.name, executor)
                    }
                    else -> null
                }
            }
        if (!task.hasQaPhases() || !qa.enabled()) return agentPhases
        val bugFix = runs.firstOrNull { it.kind == ExecutionKind.BUGFIX }?.let { ran(BUG_FIX, it) } ?: next(task, BUG_FIX)
        return agentPhases + bugFix
    }

    private fun ran(
        phase: String,
        run: PhaseExecution,
    ): TaskPhaseEngine {
        val local = run.workerId == LOCAL_WORKER_ID
        return TaskPhaseEngine(
            phase = phase,
            state = PhaseEngineState.RAN,
            engine = run.engineId,
            model = run.model,
            reportedModel = reportedModelOf(factsOf(run)),
            runner = if (local) RunRunner.LOCAL else RunRunner.EXTERNAL,
            agent = if (local) null else run.claimedBy ?: run.requiredAgent,
        )
    }

    /**
     * What a run of [task]'s [phase] started now would run on — resolved, nothing launched: on [executor]'s agent (null: any
     * agent serving the phase), with no engine of this server, or on this server's engine and model for the phase — the
     * ones the task keeps ([EngineSelector.resolve]).
     */
    private fun next(
        task: DeliveryTask,
        phase: String,
        executor: ExecutorChoice = ExecutorChoice.LOCAL,
    ): TaskPhaseEngine {
        if (executor.external) {
            return TaskPhaseEngine(
                phase,
                PhaseEngineState.NEXT,
                engine = null,
                model = null,
                reportedModel = null,
                runner = RunRunner.EXTERNAL,
                agent = executor.agentName,
            )
        }
        val choice = engineSelector.resolve(task.id!!, phase)
        return TaskPhaseEngine(
            phase,
            PhaseEngineState.NEXT,
            choice.engine.id,
            choice.model,
            reportedModel = null,
            runner = RunRunner.LOCAL,
            agent = null,
        )
    }

    /** [snapshot]'s head, with how many runs it was current for — [runs], by version. */
    private fun headOf(
        snapshot: TaskSettingsSnapshot,
        runs: Map<Int, Int>,
    ) = TaskSnapshotHead(
        snapshot.version,
        snapshot.reason,
        snapshot.createdAt,
        snapshot.createdBy,
        changedKeys = changedOf(snapshot),
        sessions = runs[snapshot.version] ?: 0,
    )

    /** The keys [snapshot] changed from the version before it; none when they cannot be read. */
    private fun changedOf(snapshot: TaskSettingsSnapshot): List<String> =
        try {
            mapper.readTree(snapshot.changedKeys).mapNotNull { node -> node.takeIf { it.isTextual }?.asText() }
        } catch (e: Exception) {
            logger.warn { "task-settings: unreadable changed keys of task ${snapshot.taskId} v${snapshot.version}: ${e.message}" }
            emptyList()
        }

    /** [run]'s facts read back; null for a run that has none, or none that can be read. */
    private fun factsOf(run: PhaseExecution): JsonNode? =
        run.runFacts?.let { text ->
            try {
                mapper.readTree(text)
            } catch (e: Exception) {
                logger.warn { "task-settings: unreadable facts of run ${run.id}: ${e.message}" }
                null
            }
        }

    private fun reportedModelOf(facts: JsonNode?): String? = facts?.path("reportedModel")?.takeIf { it.isTextual }?.asText()

    private companion object {
        /** The phases an agent session runs. */
        val AGENT_PHASES = setOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)

        /** The engine key of a QA bug fix's sessions ([com.synder.cruise.delivery.engine.EngineSelector.resolve]). */
        const val BUG_FIX = "BugFix"
    }
}
