package com.synder.cruise.sources.collector.domain

/** What a snapshot item is. */
enum class SourceItemKind {
    /** The task's own issue: ticket.md. */
    JIRA_ISSUE,

    /** The task's own text, a task made in Cruise with no Jira issue: ticket.md. */
    CRUISE_TASK,

    /** The GitHub issue a GitHub task is: ticket.md. */
    GITHUB_ISSUE,

    /** A file attached to the issue. */
    JIRA_ATTACHMENT,

    /** Another Jira issue the ticket links to. */
    JIRA_LINKED_ISSUE,

    /** A Figma design the ticket links to: its screens, rendered and outlined. */
    FIGMA,

    /** A repository of the task, at the commit its base branch was on. */
    REPOSITORY,

    /** A Confluence page the ticket links to: its body, its images beside it. */
    CONFLUENCE_PAGE,

    /** The organization's own data, read from its data API by a recipe: a job, an account. */
    DATA_API,

    /** The log lines of one id, read from CloudWatch Logs over the window the data API gave. */
    LOGS,
}
