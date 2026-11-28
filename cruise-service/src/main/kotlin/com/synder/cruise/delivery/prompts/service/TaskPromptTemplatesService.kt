package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateInvalid
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.dto.PromptLevel
import com.synder.cruise.delivery.prompts.dto.TaskPromptTemplateEdit
import com.synder.cruise.delivery.prompts.dto.TaskPromptTemplateView
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskOwnership
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsResponse
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.delivery.snapshot.service.TaskSettingsViewService
import com.synder.cruise.security.Caller
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service

/**
 * A prompt text for one task: each prompt key's text the task keeps beside its project's now ([list]), a text of
 * the task's own written — checked as the project's editor checks one — and kept as the task's next settings version
 * ([save]), and the project's template taken back ([reset]). From the task's next session on: a session running keeps the
 * version it started on.
 *
 * Written by the project's prompt editors alone — a MANAGER of the organization, a LEAD or PROJECT_MANAGER of the project
 * ([PromptTemplateService.mayEdit]). Read by them and by the task's owner ([TaskOwnership]): the session runs the text under
 * the owner's GitHub token, so the owner sees what it says, and is told when it changes
 * ([com.synder.cruise.delivery.service.TaskPromptChangeNotices]). Anybody else is refused (403). A task of another project is
 * not found.
 */
@Service
class TaskPromptTemplatesService(
    private val tasks: DeliveryTaskRepository,
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService,
    private val templates: PromptTemplateSource,
    private val taskSettingsViewService: TaskSettingsViewService,
    private val users: UserRepository,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
) {
    /**
     * Each prompt key of task [taskId], in [PromptKey]'s order: the template and text its next session is rendered with —
     * what it keeps ([PromptTemplateSource.forTask]), its project's for a task with no snapshot — and its project's now.
     */
    fun list(taskId: UUID): List<TaskPromptTemplateView> {
        val task = taskOf(taskId)
        if (!PromptTemplateService.mayEdit(PromptLevel.PROJECT) && !TaskOwnership.mayDecide(task, taskGitHubIdentityService.ownerOf(task))) {
            throw AccessDeniedException(NOT_READER)
        }
        val project = templates.forProject(task.projectId)
        val current = taskSettingsSnapshotsService.current(taskId)
        val keeps = if (current == null) project else templates.forTask(task)
        val recorded = current?.let(taskSettingsSnapshotsService::promptsOf).orEmpty()
        return PromptKey.entries.map { key ->
            TaskPromptTemplateView(
                key = key.name,
                next = TemplateUse.of(keeps[key]),
                body = keeps[key].body,
                backend = TemplateUse.of(project[key]),
                backendBody = project[key].body,
                setForTask = recorded[key.name]?.source == PromptSource.TASK,
            )
        }
    }

    /**
     * [edit]'s text as task [taskId]'s own template of [key] ([TaskSettingsSnapshotsService.ownPrompt]), answered as `GET /settings`
     * answers. 400 for no [TaskPromptTemplateEdit.baseVersion], and ([PromptTemplateInvalid]) for a text
     * [PromptTemplateRenderer.problems] finds anything wrong with; 409 for a task that has not started, and when the
     * version the text was written over is no longer its current one. The text the task keeps already: no new version.
     */
    fun save(
        taskId: UUID,
        key: PromptKey,
        edit: TaskPromptTemplateEdit,
    ): TaskSettingsResponse {
        requireEditor()
        val task = taskOf(taskId)
        val base = requireNotNull(edit.baseVersion) { "baseVersion is required: the settings version the text is written over" }
        val text = PromptTemplateRenderer.normalize(edit.body.orEmpty())
        val problems = PromptTemplateRenderer.problems(key, text)
        if (problems.isNotEmpty()) throw PromptTemplateInvalid(problems)
        val author = Caller.email()
        val after = taskSettingsSnapshotsService.ownPrompt(task, author, author?.let(users::findByEmail)?.id, base, key, text)
        AuditNote.set(
            if (after.version == base) {
                "${task.issueKey}: its ${key.name} prompt is that text already — its settings stay v${after.version}"
            } else {
                "${task.issueKey}: its ${key.name} prompt is the task's own text ${describe(
                    taskSettingsSnapshotsService.promptsOf(after)[key.name],
                )} " +
                    "— settings v${after.version}"
            },
        )
        return taskSettingsViewService.settings(taskId)
    }

    /**
     * Task [taskId]'s template of [key] its project's again, as it is now — whatever the task kept, its own text or an older
     * version of the project's — as its next settings version ([TaskSettingsSnapshotsService.edit]), answered as `GET /settings`
     * answers. 400 for no [baseVersion]; 409 for a task that has not started, and when [baseVersion] is no longer its current
     * version. The project's already: no new version.
     */
    fun reset(
        taskId: UUID,
        key: PromptKey,
        baseVersion: Int?,
    ): TaskSettingsResponse {
        requireEditor()
        val task = taskOf(taskId)
        val base = requireNotNull(baseVersion) { "baseVersion is required: the settings version the reset is made over" }
        val after = taskSettingsSnapshotsService.edit(task, Caller.email(), base, modelsByPhase = null, take = listOf(key.name))
        AuditNote.set(
            if (after.version == base) {
                "${task.issueKey}: its ${key.name} prompt is its project's already — its settings stay v${after.version}"
            } else {
                "${task.issueKey}: its ${key.name} prompt is its project's again (${describe(
                    taskSettingsSnapshotsService.promptsOf(after)[key.name],
                )}) " +
                    "— settings v${after.version}"
            },
        )
        return taskSettingsViewService.settings(taskId)
    }

    private fun taskOf(taskId: UUID): DeliveryTask =
        tasks.findById(taskId).orElse(null) ?: throw NotFoundException("Delivery task not found: $taskId")

    /** A template as an audit note names it: `TASK v2`, `PROJECT v5`, `BUILTIN`. */
    private fun describe(use: TemplateUse?): String =
        use?.let { listOfNotNull(it.source.name, it.version?.let { v -> "v$v" }).joinToString(" ") } ?: "none recorded"

    private fun requireEditor() {
        if (!PromptTemplateService.mayEdit(PromptLevel.PROJECT)) throw AccessDeniedException(REFUSED)
    }

    private companion object {
        const val REFUSED = "Only a manager of the organization, or a Lead or Project Manager of the project, writes a task's own prompts"
        const val NOT_READER =
            "Only the task's owner, a manager of the organization, or a Lead or Project Manager of the project reads a task's prompts"
    }
}
