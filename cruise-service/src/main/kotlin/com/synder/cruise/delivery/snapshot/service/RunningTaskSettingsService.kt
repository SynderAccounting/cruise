package com.synder.cruise.delivery.snapshot.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.dto.PromptLevel
import com.synder.cruise.delivery.prompts.service.PromptTemplateService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.snapshot.TaskScopedSettings
import com.synder.cruise.security.Caller
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * "Also apply to running tasks": a save of a kept key — the Model per phase, a prompt — in the project's or the organization's
 * settings reaches only the tasks that start afterwards; right after it the page asks whether the tasks under way should take
 * it too. A task under way is one not DONE that has a settings snapshot.
 *
 * [reach] counts the tasks that keep something else of the key, [apply] gives each of them the project's as its next version
 * ([TaskSettingsSnapshotsService.applyProject]) — from its next session on: a session running keeps its own. A task that has the key
 * set for it alone (`from: TASK`) keeps it, always. Each task is compared with its own project as it is now: for the
 * organization's scope each project is visited as itself ([TenantContext.run]), so a project with a value of its own of the
 * key sees nothing of the organization's save.
 *
 * Who may: whoever may save the key at that level — the open project's Model per phase and prompts its organization's MANAGER
 * or its PROJECT_MANAGER or LEAD ([SettingsService.mayChange], [PromptTemplateService.mayEdit]); the organization's, its MANAGER.
 */
@Service
class RunningTaskSettingsService(
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService,
    private val tasks: DeliveryTaskRepository,
    private val projects: ProjectRepository,
    private val tenants: TenantSource,
) {
    /**
     * How many tasks under way in [scope] keep something else of kept [key] than their project has now, and how many of them
     * have it set for the task alone.
     */
    fun reach(
        key: String,
        scope: RunningTasksScope,
    ): RunningTasksReach {
        requireMayApply(key, scope)
        val found = inScope(scope) { projectId -> differing(key, projectId) }
        return RunningTasksReach(differ = found.size, setForTask = found.count { it.setForTask })
    }

    /**
     * Kept [key] of each task's project, as it is now, given to every task under way in [scope] that keeps something else of
     * it — but one that has it set for the task alone — as the task's next version, reason PROJECT_APPLIED, by the caller. A
     * task that cannot be written is logged and counted in neither; the audit note names the tasks of each kind.
     */
    fun apply(request: RunningTasksApply): RunningTasksApplied {
        val key = requireNotNull(request.key?.takeIf { it.isNotBlank() }) { "key is required: the setting or prompt key saved" }
        val scope = requireNotNull(request.scope) { "scope is required: PROJECT or ORG" }
        requireMayApply(key, scope)
        val author = Caller.email()
        val outcomes =
            inScope(scope) { projectId ->
                differing(key, projectId).map { task ->
                    when {
                        task.setForTask -> task.task.issueKey to Outcome.KEPT
                        write(task, key, author) -> task.task.issueKey to Outcome.APPLIED
                        else -> task.task.issueKey to Outcome.NOT_WRITTEN
                    }
                }
            }
        val byOutcome = outcomes.groupBy({ it.second }, { it.first })
        val applied = byOutcome[Outcome.APPLIED].orEmpty()
        val kept = byOutcome[Outcome.KEPT].orEmpty()
        AuditNote.set(
            listOfNotNull(
                "$key (${scope.name.lowercase()}): applied to ${applied.size} running task(s)${keysOf(applied)}",
                kept.takeIf { it.isNotEmpty() }?.let { "${it.size} set for the task kept theirs${keysOf(it)}" },
                byOutcome[Outcome.NOT_WRITTEN]?.let { "${it.size} not written${keysOf(it)}" },
            ).joinToString("; "),
        )
        return RunningTasksApplied(applied = applied.size, skipped = kept.size)
    }

    /**
     * The tasks under way of the open project — [projectId] — whose kept [key] is not what the project has now, each with
     * whether it is set for the task alone.
     */
    private fun differing(
        key: String,
        projectId: UUID,
    ): List<Differing> {
        val current = taskSettingsSnapshotsService.currentOfTasksUnderWay()
        if (current.isEmpty()) return emptyList()
        // The project's now, of the one kind the key is.
        val setting = key in TaskScopedSettings.keptKeys
        val values = if (setting) taskSettingsSnapshotsService.live() else emptyMap()
        val prompts = if (setting) emptyMap() else taskSettingsSnapshotsService.livePrompts(projectId)
        val differ = current.filter { taskSettingsSnapshotsService.differsFromProject(it, key, values, prompts) }
        if (differ.isEmpty()) return emptyList()
        val byId = tasks.findAllById(differ.map { it.taskId }).associateBy { it.id }
        return differ.mapNotNull { snapshot ->
            byId[snapshot.taskId]?.let { Differing(it, snapshot.version, taskSettingsSnapshotsService.setForTask(snapshot, key)) }
        }
    }

    /** [key] of its project's given to [differing]'s task: whether a new version was written. A failure is logged, not thrown. */
    private fun write(
        differing: Differing,
        key: String,
        author: String?,
    ): Boolean =
        try {
            taskSettingsSnapshotsService.applyProject(differing.task, author, key).version > differing.version
        } catch (e: Exception) {
            logger.warn { "task-settings: $key of its project's was not applied to task ${differing.task.issueKey}: ${e.message}" }
            false
        }

    /**
     * [block] for the open project — or, for [RunningTasksScope.ORG], for every project of its organization that is not
     * archived, each as itself: its own settings and templates read, its own tasks written. What each answered, together.
     */
    private fun <T> inScope(
        scope: RunningTasksScope,
        block: (UUID) -> List<T>,
    ): List<T> {
        val tenant = tenants.current()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException(NO_ORGANIZATION)
        return when (scope) {
            RunningTasksScope.PROJECT ->
                block(requireNotNull(tenant.projectId) { "Open a project first: its running tasks are the ones reached" })
            RunningTasksScope.ORG ->
                projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(tenant.orgId).flatMap { project ->
                    TenantContext.run(Tenant(tenant.orgId, project.id, project.storageKey)) { block(project.id!!) }
                }
        }
    }

    /** Refuses (403) a caller who may not save kept [key] at [scope]'s level; 400 for a key no task keeps. */
    private fun requireMayApply(
        key: String,
        scope: RunningTasksScope,
    ) {
        require(key in TaskSettingsSnapshotsService.KEPT_KEYS) {
            "\"$key\" is not something a task keeps — expected one of ${TaskSettingsSnapshotsService.KEPT_KEYS.joinToString(", ")}"
        }
        val models = key == DeliverySettingKeys.MODELS_BY_PHASE
        val may =
            when (scope) {
                RunningTasksScope.PROJECT ->
                    if (models) SettingsService.mayChange(SettingLevel.PROJECT, key) else PromptTemplateService.mayEdit(PromptLevel.PROJECT)
                RunningTasksScope.ORG ->
                    if (models) SettingsService.mayChange(SettingLevel.ORG, key) else PromptTemplateService.mayEdit(PromptLevel.ORG)
            }
        if (may) return
        throw AccessDeniedException(
            when {
                scope == RunningTasksScope.ORG -> ORG_REFUSED
                models -> MODELS_REFUSED
                else -> PROMPTS_REFUSED
            },
        )
    }

    /** " (KEY-1, KEY-2)" for the tasks' [keys] — the first [KEYS_NAMED], and how many more; nothing for none. */
    private fun keysOf(keys: List<String>): String =
        if (keys.isEmpty()) {
            ""
        } else {
            keys.joinToString(", ", prefix = " (", postfix = ")", limit = KEYS_NAMED, truncated = "${keys.size - KEYS_NAMED} more")
        }

    /** A task under way whose kept key is not its project's now: its [version] then, and whether the key is [setForTask]. */
    private data class Differing(
        val task: DeliveryTask,
        val version: Int,
        val setForTask: Boolean,
    )

    /** What an apply did with one task. */
    private enum class Outcome { APPLIED, KEPT, NOT_WRITTEN }

    private companion object {
        /** How many tasks' keys an audit note names of each kind: its summary is kept to a few lines. */
        const val KEYS_NAMED = 20

        const val NO_ORGANIZATION = "Running tasks belong to an organization, and you are in none"

        const val ORG_REFUSED = "Only a manager of the organization applies its settings to the running tasks of its projects"

        const val MODELS_REFUSED =
            "Only a manager of the organization, or a Lead or Project Manager of the project, applies its AI engine and model to its running tasks"

        const val PROMPTS_REFUSED =
            "Only a manager of the organization, or a Lead or Project Manager of the project, applies its prompts to its running tasks"
    }
}
