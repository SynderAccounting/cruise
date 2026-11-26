package com.synder.cruise.delivery.snapshot.dto

/**
 * `GET /api/delivery/{taskId}/settings` — and the answer of `PUT …/settings` and `POST …/settings/use-project`: the settings
 * the task runs on. [snapshot] is its current version — null, as every entry's `snapshot` is, before its first start. An
 * entry's `next` is what the task's next session uses: the snapshot's value for what the task keeps (the engine and
 * model of each phase, the prompt templates), the project's now (`backend`) for the rest. [canUseProject] and [canEdit] —
 * one rule: the caller may change what the task keeps (its owner, a manager, the project's manager; a task that has
 * started). [canEditPrompts]: the caller reads and writes the task's own prompt texts (`/prompt-templates`) — the
 * project's prompt editors: a manager, a lead or a project manager of the project. [projectDiffers]: something the task
 * keeps from its project is not what the project has now — an item set for the task alone is not counted.
 */
data class TaskSettingsResponse(
    val snapshot: TaskSnapshotHead?,
    val entries: List<TaskSettingEntry>,
    val prompts: List<TaskPromptEntry>,
    val phases: List<TaskPhaseEngine>,
    val versions: List<TaskSnapshotHead>,
    val canUseProject: Boolean,
    val canEdit: Boolean,
    val canEditPrompts: Boolean,
    /**
     * The caller reads the task's prompt texts (`GET /prompt-templates`): a prompt editor, and the task's owner — whose GitHub
     * token the session works under — a manager or the project's manager ([com.synder.cruise.delivery.service.TaskOwnership]).
     */
    val canReadPrompts: Boolean = false,
    val projectDiffers: Boolean,
)
