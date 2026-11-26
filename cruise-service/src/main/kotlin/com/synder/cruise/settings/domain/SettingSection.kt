package com.synder.cruise.settings.domain

/**
 * A part of a settings page, in page order. [id] is unique on its [page] and, on the organization's page, names the card's
 * connection test (`/api/integrations/health/{id}`; the AI engine keys and the Claude subscription have none).
 */
enum class SettingSection(
    val id: String,
    val page: SettingLevel,
) {
    PROJECT_AI_ENGINES("ai-engines", SettingLevel.PROJECT),
    PROJECT_EXECUTION("execution", SettingLevel.PROJECT),
    PROJECT_JIRA("jira", SettingLevel.PROJECT),
    PROJECT_REPOSITORIES("repositories", SettingLevel.PROJECT),
    PROJECT_PR_REVIEW("pr-review", SettingLevel.PROJECT),
    PROJECT_QA("qa", SettingLevel.PROJECT),
    PROJECT_SOURCES("sources", SettingLevel.PROJECT),

    /** Tasks made in Cruise: key prefix and where new tasks go. */
    PROJECT_TASKS("tasks", SettingLevel.PROJECT),

    /** Where Cruise tells people how a task goes, whom it mentions, and the task's Slack channel. */
    PROJECT_NOTIFICATIONS("notifications", SettingLevel.PROJECT),

    /** Tasks from GitHub issues: whether, by which label, as which types. */
    PROJECT_GITHUB_INTAKE("github-issues", SettingLevel.PROJECT),
    ORG_JIRA("jira", SettingLevel.ORG),
    ORG_GITHUB("github", SettingLevel.ORG),
    ORG_CIRCLECI("circleci", SettingLevel.ORG),
    ORG_FIGMA("figma", SettingLevel.ORG),
    ORG_CONFLUENCE("confluence", SettingLevel.ORG),
    ORG_DATA_API("data-api", SettingLevel.ORG),
    ORG_CLOUDWATCH("cloudwatch", SettingLevel.ORG),
    ORG_SLACK("slack", SettingLevel.ORG),
    ORG_TEST_SERVER("test-server", SettingLevel.ORG),
    ORG_FILES("files", SettingLevel.ORG),
    ORG_AI_ENGINE_KEYS("ai-engine-keys", SettingLevel.ORG),
    ORG_CLAUDE("claude", SettingLevel.ORG),
    PLATFORM_EXECUTION("execution-paths", SettingLevel.PLATFORM),
    PLATFORM_AGENT_BUILDS("agent-builds", SettingLevel.PLATFORM),
    PLATFORM_SCHEDULING("scheduling", SettingLevel.PLATFORM),
    PLATFORM_WATCHDOG("watchdog", SettingLevel.PLATFORM),
    PLATFORM_AGENT_SESSIONS("agent-sessions", SettingLevel.PLATFORM),
    PLATFORM_SOURCES("sources", SettingLevel.PLATFORM),
    PLATFORM_SIGNUP("sign-up", SettingLevel.PLATFORM),
    PLATFORM_INTEGRATIONS("integrations", SettingLevel.PLATFORM),
    PLATFORM_INVITATIONS("invitations", SettingLevel.PLATFORM),
    PLATFORM_EMAIL("email", SettingLevel.PLATFORM),
}
