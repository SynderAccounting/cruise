package com.synder.cruise.delivery.snapshot.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.domain.TaskPromptRow
import com.synder.cruise.delivery.prompts.repository.TaskPromptRowRepository
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.snapshot.KeptSettings
import com.synder.cruise.delivery.snapshot.ModelsByPhaseValue
import com.synder.cruise.delivery.snapshot.OwnTransaction
import com.synder.cruise.delivery.snapshot.SettingValue
import com.synder.cruise.delivery.snapshot.TaskPromptsChanged
import com.synder.cruise.delivery.snapshot.TaskScopedSettings
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.repository.TaskSettingsSnapshotRepository
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.settings.service.SettingsLookup
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The settings a task runs on, as versions of a snapshot (`task_settings`). Version 1 is taken at the task's first
 * accepted start ([com.synder.cruise.delivery.service.DeliveryService]) or, for a task already under way, at its next
 * run ([com.synder.cruise.delivery.execution.LocalPhaseExecutor],
 * [com.synder.cruise.delivery.external.service.ExternalAgentDispatchService]). A task keeps two things of its current version
 * ([KeptSettings]): the engine and model of each phase ([keptModelsByPhase]) and its prompt templates. Every other
 * setting its sessions read live, and a run records which of those differed ([drift]). What a task keeps changes only as
 * a new version: [useProject], [edit], [ownPrompt] or [applyProject].
 *
 * A value is the raw string of the row that applies, with its level, read as [SettingsLookup] reads it. A prompt key's
 * template is the one a session of the task's project is rendered with ([PromptTemplateSource]): its source and
 * version, or a built-in text's hash.
 *
 * Writing a snapshot never fails what asked for it: a failure is logged and answered as no version.
 */
@Service
class TaskSettingsSnapshotsService(
    private val snapshots: TaskSettingsSnapshotRepository,
    private val lookup: SettingsLookup,
    private val templates: PromptTemplateSource,
    private val executions: PhaseExecutionRepository,
    private val tasks: DeliveryTaskRepository,
    private val mapper: ObjectMapper,
    private val own: OwnTransaction,
    private val kept: KeptSettings,
    private val taskTexts: TaskPromptRowRepository,
    /** Told of a version that changed the task's prompt texts ([TaskPromptsChanged]); null only in tests. */
    private val events: ApplicationEventPublisher? = null,
) {
    /** [task]'s current version, writing version 1 first when it has none; [author] started it. Never throws: null on failure. */
    fun ensure(
        task: DeliveryTask,
        author: String?,
    ): Int? = ensureSnapshot(task.id!!, task.projectId, author)?.version

    /**
     * [ensure], once the surrounding transaction has committed (now, with none open): a start that rolls back takes no
     * snapshot, a failing snapshot leaves the start accepted, and a task created in the same transaction exists for
     * version 1 to refer to.
     */
    fun ensureAfterCommit(
        task: DeliveryTask,
        author: String?,
    ) {
        val taskId = task.id!!
        val projectId = task.projectId
        own.afterCommit("task-settings: the snapshot of task $taskId was not written") { ensureSnapshot(taskId, projectId, author) }
    }

    /** The task's current snapshot, version 1 written first when none, for a run being opened. Null on failure or for a task not in the open project. */
    fun ensureSnapshot(taskId: UUID): TaskSettingsSnapshot? = ensureSnapshot(taskId, projectId = null, author = null)

    /**
     * Takes [task]'s project's settings as its next version (reason USE_PROJECT, by [author]): every task-scoped value
     * and template as they apply now, a task-only value ([SettingSource.TASK]) or prompt text ([PromptSource.TASK])
     * included. `changed_keys` are the keys whose value (with level) or template (source, version, hash) differs from the
     * current version; if none, no new version and the current one is answered. Two at once write one version and both
     * get it. A running session keeps its version; the next one uses this.
     *
     * In a transaction of its own; refused (409) for a task with no snapshot yet (it takes its project's at start).
     */
    fun useProject(
        task: DeliveryTask,
        author: String?,
    ): TaskSettingsSnapshot = writeNext(task, SnapshotReason.USE_PROJECT, author) { Next(live(), livePrompts(task.projectId)) }

    /**
     * Changes what [task] keeps for it alone (reason EDIT, by [author], over [baseVersion], the one its owner saw):
     * [modelsByPhase], an already checked `delivery.models-by-phase` ([ModelsByPhaseValue]), becomes the task's own
     * (`from: TASK`) unless the version keeps it already; each key of [take] ([KEPT_KEYS]) becomes its project's as it
     * applies now, its own value given up. Other keys stay, and `changed_keys` names only keys that really changed;
     * if none, no new version and the current one is answered. A running session keeps its version.
     *
     * In a transaction of its own; refused (409) for a task with no snapshot yet, and when [baseVersion] is not
     * current ([changedSince]).
     */
    fun edit(
        task: DeliveryTask,
        author: String?,
        baseVersion: Int,
        modelsByPhase: String?,
        take: Collection<String>,
    ): TaskSettingsSnapshot =
        writeNext(task, SnapshotReason.EDIT, author, baseVersion) { current ->
            val own =
                modelsByPhase
                    ?.takeUnless { sameModels(kept.modelsByPhase(current), it) }
                    ?.let { mapOf(DeliverySettingKeys.MODELS_BY_PHASE to SettingValue(it, SettingSource.TASK)) }
                    .orEmpty()
            taken(current, task.projectId, take, own)
        }

    /**
     * Takes kept [key] of the project's, as it applies now, into the task (reason PROJECT_APPLIED, by [author]): a save
     * of the project's applied to a task under way. Only [key] changes. A task with [key] set for it alone
     * ([setForTask]) keeps its own, and one that already has the project's gets nothing written; the current version
     * is answered for both. In a transaction of its own; refused (409) for a task with no snapshot.
     */
    fun applyProject(
        task: DeliveryTask,
        author: String?,
        key: String,
    ): TaskSettingsSnapshot =
        writeNext(task, SnapshotReason.PROJECT_APPLIED, author) { current ->
            if (setForTask(current, key)) null else taken(current, task.projectId, listOf(key))
        }

    /**
     * Stores [body], an already checked text of [key] ([PromptTemplateRenderer.problems]), as [task]'s own template: the
     * task's next text version of [key] ([TaskPromptRow], by [authorId]), kept by the next settings version (reason EDIT,
     * by [author], over [baseVersion], the one the caller saw) as `{source: TASK, version}`. Other keys stay. A text the
     * task keeps already writes nothing and the current version is answered. A running session keeps its version.
     *
     * In a transaction of its own (text and version are written together or neither); refused (409) for a task with no
     * snapshot yet, when [baseVersion] is no longer current, and when another text of [key] was written at the same moment.
     */
    fun ownPrompt(
        task: DeliveryTask,
        author: String?,
        authorId: UUID?,
        baseVersion: Int,
        key: PromptKey,
        body: String,
    ): TaskSettingsSnapshot {
        val taskId = task.id!!
        // What the task's sessions are rendered with now: the same text again is no change.
        val keeps = templates.forTask(task)[key].body
        return try {
            writeNext(task, SnapshotReason.EDIT, author, baseVersion) { current ->
                if (keeps == body) return@writeNext null
                val version = (taskTexts.findLatestVersion(taskId, key.name) ?: 0) + 1
                taskTexts.saveAndFlush(TaskPromptRow(taskId, key.name, version, body, authorId))
                Next(valuesOf(current), promptsOf(current) + (key.name to TemplateUse(PromptSource.TASK, version)))
            }
        } catch (e: DataIntegrityViolationException) {
            // Somebody wrote a text of the key at the same moment: theirs stands.
            logger.info { "task-settings: a ${key.name} text of task $taskId lost to one written at the same moment: ${e.message}" }
            throw IllegalStateException(changedSince(current(taskId)?.version ?: baseVersion))
        }
    }

    /** Whether [snapshot] keeps [key] set for the task alone (own value or own prompt text), not taken from its project. */
    fun setForTask(
        snapshot: TaskSettingsSnapshot,
        key: String,
    ): Boolean =
        if (PromptKey.entries.any { it.name == key }) {
            promptsOf(snapshot)[key]?.source == PromptSource.TASK
        } else {
            valuesOf(snapshot)[key]?.from == SettingSource.TASK
        }

    /** [current]'s values and templates with each key of [take] taken from the project as it applies now, and [own] over them. */
    private fun taken(
        current: TaskSettingsSnapshot,
        projectId: UUID?,
        take: Collection<String>,
        own: Map<String, SettingValue> = emptyMap(),
    ): Next {
        val (settings, prompts) = take.partition { it in TaskScopedSettings.keptKeys }
        val projectValues = if (settings.isEmpty()) emptyMap() else live().filterKeys { it in settings }
        val projectPrompts = if (prompts.isEmpty()) emptyMap() else livePrompts(projectId).filterKeys { it in prompts }
        return Next(valuesOf(current) + projectValues + own, promptsOf(current) + projectPrompts)
    }

    /**
     * Writes [task]'s next version ([reason], by [author]) from what [next] makes of the current one. [next] answering
     * null, or nothing that differs from the current version, writes nothing and answers the current one. With
     * [baseVersion] (the one the caller saw): refused (409) when it is not current or somebody wrote the next one first.
     * Without it, a version written first is read again and [next] applied over it, so two taking the same at once write
     * one version and both get it, and a change written meanwhile is never answered as this one ([RACE_ATTEMPTS] tries,
     * then 409). Each try in a transaction of its own ([OwnTransaction]); refused (409) for a task with no snapshot.
     */
    private fun writeNext(
        task: DeliveryTask,
        reason: SnapshotReason,
        author: String?,
        baseVersion: Int? = null,
        next: (TaskSettingsSnapshot) -> Next?,
    ): TaskSettingsSnapshot {
        val taskId = task.id!!
        repeat(RACE_ATTEMPTS) {
            // The prompt keys this version changes: the task's owner is told of those.
            var promptsChanged = emptyList<String>()
            val (snapshot, lost) =
                own.now {
                    val current = current(taskId) ?: throw IllegalStateException(NOT_STARTED)
                    if (baseVersion != null && baseVersion != current.version) throw IllegalStateException(changedSince(current.version))
                    val (values, prompts) = next(current) ?: return@now (current to false)
                    val changed = changedKeys(current, values, prompts)
                    if (changed.isEmpty()) return@now (current to false)
                    val written =
                        snapshots.insertNext(
                            taskId = taskId,
                            projectId = task.projectId ?: current.projectId!!,
                            version = current.version + 1,
                            reason = reason.name,
                            settingValues = mapper.writeValueAsString(values.mapValues { (_, value) -> value.toJson() }),
                            prompts = mapper.writeValueAsString(prompts.mapValues { (_, use) -> useJson(use) }),
                            changedKeys = mapper.writeValueAsString(changed),
                            createdBy = author,
                        )
                    // Somebody wrote this version first: a change over the version the caller saw would be lost in theirs.
                    if (written == 0 && baseVersion != null) throw IllegalStateException(changedSince(current.version + 1))
                    if (written != 0) promptsChanged = changed.filter { key -> PromptKey.entries.any { it.name == key } }
                    if (written == 0) (current to true) else (current(taskId) ?: current) to false
                } ?: throw IllegalStateException(NOT_STARTED)
            // After its transaction committed: whoever is told reads the version that is there.
            if (!lost && promptsChanged.isNotEmpty()) {
                events?.publishEvent(TaskPromptsChanged(taskId, snapshot.version, reason, author, promptsChanged))
            }
            if (!lost) return snapshot
        }
        throw IllegalStateException(changedSince(current(taskId)?.version ?: 0))
    }

    /** Whether [kept], the raw `delivery.models-by-phase` a version keeps (`{}` when unset), says what [given] says as JSON. */
    private fun sameModels(
        kept: String?,
        given: String,
    ): Boolean =
        try {
            mapper.readTree(kept ?: NO_MODELS) == mapper.readTree(given)
        } catch (e: Exception) {
            logger.debug { "task-settings: a kept models-by-phase that cannot be read differs from any given: ${e.message}" }
            false
        }

    /** The keys whose [values] (value and level) or [prompts] (source, version, hash) differ from [snapshot], in the tab's order. */
    private fun changedKeys(
        snapshot: TaskSettingsSnapshot,
        values: Map<String, SettingValue>,
        prompts: Map<String, TemplateUse>,
    ): List<String> {
        val recorded = valuesOf(snapshot)
        val recordedPrompts = promptsOf(snapshot)
        return values.filter { (key, now) -> recorded[key]?.sameAs(now) != true }.keys.toList() +
            prompts.filter { (key, now) -> recordedPrompts[key] != now }.keys.toList()
    }

    private data class Next(
        val values: Map<String, SettingValue>,
        val prompts: Map<String, TemplateUse>,
    )

    fun current(taskId: UUID): TaskSettingsSnapshot? = snapshots.findFirstByTaskIdOrderByVersionDesc(taskId)

    fun version(
        taskId: UUID,
        version: Int,
    ): TaskSettingsSnapshot? = snapshots.findByTaskIdAndVersion(taskId, version)

    fun versions(taskId: UUID): List<TaskSettingsSnapshot> = snapshots.findByTaskIdOrderByVersionAsc(taskId)

    fun currentOfTasksUnderWay(): List<TaskSettingsSnapshot> = snapshots.findCurrentOfTasksNotIn(DeliveryPhase.DONE)

    /**
     * Whether kept [key] of [snapshot] differs from the project's now ([values] as [live] reads them, [prompts] as
     * [livePrompts]): a value by value and level (one set for the task alone always differs), a template by source and
     * version. Two built-in templates are the same whatever hash each recorded: a built-in text is not kept.
     */
    fun differsFromProject(
        snapshot: TaskSettingsSnapshot,
        key: String,
        values: Map<String, SettingValue>,
        prompts: Map<String, TemplateUse>,
    ): Boolean {
        if (key in TaskScopedSettings.keptKeys) {
            val now = values[key] ?: return false
            return valuesOf(snapshot)[key]?.sameAs(now) != true
        }
        val now = prompts[key] ?: return false
        val kept = promptsOf(snapshot)[key] ?: return true
        return kept != now && !(kept.source == PromptSource.BUILTIN && now.source == PromptSource.BUILTIN)
    }

    /** The task-scoped settings as they apply now, in a snapshot's shape and the tab's order; one query. */
    fun live(): Map<String, SettingValue> {
        val rows = lookup.effectiveAll(TaskScopedSettings.keys)
        return TaskScopedSettings.keys.associateWith { key -> rows[key]?.let(::valueOf) ?: SettingValue.DEFAULT }
    }

    /**
     * The task-scoped settings whose [live] value differs from [snapshot]'s, in value or level: what a run launched now
     * runs on differently. A key the snapshot does not hold, or the task keeps ([TaskScopedSettings.keptKeys]), is left
     * out: a run uses the kept value, so nothing drifts.
     */
    fun drift(
        snapshot: TaskSettingsSnapshot,
        live: Map<String, SettingValue> = live(),
    ): Map<String, SettingValue> {
        val recorded = valuesOf(snapshot)
        return live.filter { (key, now) -> key !in TaskScopedSettings.keptKeys && recorded[key]?.let { !it.sameAs(now) } ?: false }
    }

    fun valuesOf(snapshot: TaskSettingsSnapshot): Map<String, SettingValue> = kept.valuesOf(snapshot)

    fun promptsOf(snapshot: TaskSettingsSnapshot): Map<String, TemplateUse> = kept.promptsOf(snapshot)

    /**
     * The engine and model of each phase the task keeps: its current version's raw `delivery.models-by-phase` (`{}` if
     * recorded unset); null when it has no snapshot or an unreadable one (logged) and runs on its project's.
     */
    fun keptModelsByPhase(taskId: UUID): String? = kept.current(taskId)?.let(kept::modelsByPhase)

    fun livePrompts(projectId: UUID?): Map<String, TemplateUse> {
        val resolved = templates.forProject(projectId)
        return PromptKey.entries.associate { it.name to TemplateUse.of(resolved[it]) }
    }

    /**
     * The latest version, version 1 written first when none (START for a task never run, MID_TASK for one under way)
     * with the values and templates in force now. Whoever loses a write race reads the winner's. A null [projectId] is
     * looked up from the task only when the version must be written. In a transaction of its own ([OwnTransaction]), so
     * a failure never marks the caller's transaction rollback-only.
     */
    private fun ensureSnapshot(
        taskId: UUID,
        projectId: UUID?,
        author: String?,
    ): TaskSettingsSnapshot? =
        try {
            own.now {
                current(taskId) ?: run {
                    val project = projectId ?: tasks.findById(taskId).orElse(null)?.projectId ?: return@now null
                    val reason = if (executions.existsByTaskId(taskId)) SnapshotReason.MID_TASK else SnapshotReason.START
                    snapshots.insertFirst(
                        taskId = taskId,
                        projectId = project,
                        reason = reason.name,
                        settingValues = mapper.writeValueAsString(live().mapValues { (_, value) -> value.toJson() }),
                        prompts = mapper.writeValueAsString(livePrompts(project).mapValues { (_, use) -> useJson(use) }),
                        createdBy = author,
                    )
                    current(taskId)
                }
            }
        } catch (e: Exception) {
            logger.warn { "task-settings: the snapshot of task $taskId was not written: ${e.message}" }
            null
        }

    private fun valueOf(row: SettingsEntry): SettingValue =
        SettingValue(
            row.value,
            when (row.level) {
                SettingLevel.PROJECT -> SettingSource.PROJECT
                SettingLevel.ORG -> SettingSource.ORG
                SettingLevel.PLATFORM -> SettingSource.PLATFORM
            },
        )

    private fun useJson(use: TemplateUse): Map<String, Any?> =
        listOfNotNull("source" to use.source.name, use.version?.let { "version" to it }, use.hash?.let { "hash" to it }).toMap()

    companion object {
        const val NOT_STARTED = "The task takes the project's settings when it starts"

        /** The keys a task keeps one by one, each set for it alone or taken from its project: the Model per phase and every prompt key. */
        val KEPT_KEYS: List<String> = TaskScopedSettings.keptKeys.toList() + PromptKey.entries.map { it.name }

        /** How many times a write with no caller-seen version is retried over a version somebody wrote first. */
        private const val RACE_ATTEMPTS = 3

        private const val NO_MODELS = "{}"

        fun changedSince(now: Int): String = "The task's settings changed since you opened them — now v$now"
    }
}
