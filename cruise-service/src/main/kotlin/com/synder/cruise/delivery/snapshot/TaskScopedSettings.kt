package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.sources.SourceSettingKeys

/**
 * The settings a task runs on — the ones its snapshot records (`task_settings.setting_values`), each with the group the
 * task's Settings tab shows it in. The one list: the snapshot, a run's drift and the tab all read it. None is a secret
 * (TaskScopedSettingsTest holds the catalog to that).
 */
object TaskScopedSettings {
    val entries: List<TaskScopedSetting> =
        listOf(
            // Kept: the engine choice reads the task's snapshot (EngineSelector.resolve).
            TaskScopedSetting(DeliverySettingKeys.MODELS_BY_PHASE, TaskSettingGroup.ENGINE, kept = true),
            TaskScopedSetting(DeliverySettingKeys.JIRA_CONTEXT_FIELDS, TaskSettingGroup.PROMPTS),
            TaskScopedSetting(SourceSettingKeys.PHASES, TaskSettingGroup.PROMPTS),
            TaskScopedSetting(DeliverySettingKeys.MAX_HANDOFF_DOC_CHARS, TaskSettingGroup.PROMPTS),
            TaskScopedSetting(DeliverySettingKeys.MAX_TURNS_PER_PHASE, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.TDD_REQUIRED, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.PR_MAX_FILES_BACKEND, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.PR_MAX_LINES_BACKEND, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.PR_MAX_FILES_FRONTEND, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.PR_TITLE_FORMAT, TaskSettingGroup.AGENT),
            TaskScopedSetting(DeliverySettingKeys.PR_FIX_CI, TaskSettingGroup.CI),
            TaskScopedSetting(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, TaskSettingGroup.CI),
            TaskScopedSetting(DeliverySettingKeys.REPO_REVIEWERS, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.REVIEWERS_FRONTEND, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.FRONTEND_PATHS, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.BOT_REVIEWERS_COUNT, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, TaskSettingGroup.REVIEWERS),
            TaskScopedSetting(DeliverySettingKeys.PRIMARY_REPO, TaskSettingGroup.REPOSITORIES),
            TaskScopedSetting(DeliverySettingKeys.BASE_BRANCH, TaskSettingGroup.REPOSITORIES),
        )

    /** The task-scoped keys, in the tab's order. */
    val keys: List<String> = entries.map { it.key }

    /** The keys a task keeps from its snapshot ([TaskScopedSetting.kept]). */
    val keptKeys: Set<String> = entries.filter { it.kept }.map { it.key }.toSet()
}
