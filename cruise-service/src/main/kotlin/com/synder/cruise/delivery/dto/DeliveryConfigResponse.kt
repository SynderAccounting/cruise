package com.synder.cruise.delivery.dto

data class DeliveryConfigResponse(
    val approvalThreshold: Int,
    /** Configured Jira project — the UI uses it for issue-key hints instead of hardcoding one. */
    val jiraProjectKey: String?,
    /** Base of an issue link, e.g. `https://your-org.atlassian.net/browse`. */
    val jiraBrowseUrl: String?,
    /** The branch every task branch starts from and merges back into (`delivery.base-branch`); null while the project names none. */
    val baseBranch: String?,
    /**
     * What each phase a task can be assigned runs on when its card does not choose — phase name → `local`, `external` or
     * `external:<agent>` — for the card's "Default — …".
     */
    val executorDefaults: Map<String, String> = emptyMap(),
    /** The project's Claude subscription, paused or missing, for the banner; null where sessions do not run here. */
    val claudeSubscription: ClaudeSubscriptionStatus? = null,
    /** Whether the project's new tasks start as Jira issues (`delivery.new-task-target`): Add Task opens on From Jira then. */
    val newTasksInJira: Boolean = false,
    /**
     * Why the caller may act on nothing in this project's Delivery — no task, no chat, no list action — or null when they may:
     * [com.synder.cruise.delivery.service.TaskActionPermission] with no task. What a task's phase decides is on the task.
     */
    val actionRefusal: String? = null,
    /** Why Sync sources has nothing to run here — the project takes its tasks from no source — or null when it has. */
    val syncRefusal: String? = null,
)
