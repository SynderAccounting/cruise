package com.synder.cruise.delivery.dto

import java.util.UUID

data class AgentTaskPayload(
    val taskId: UUID,
    val issueKey: String,
    val summary: String,
    val ownerEmail: String?,
    /**
     * Where the task reports its progress: JIRA — [issueKey] is a Jira issue's — or NONE, a task made in Cruise:
     * no Jira issue exists, and the `jira` block carries the task's own text — or GITHUB, a task made from GitHub
     * issue [trackerRef]: the `jira` block carries the issue's text and comments.
     */
    val tracker: String = "JIRA",
    /** The GitHub issue a GITHUB task is, `org/repo#123`; null for any other task. */
    val trackerRef: String? = null,
    /** Every GitHub issue linked to the task, `org/repo#123`: its pull request's body ends with `Closes <issue>` for each. */
    val closesIssues: List<String> = emptyList(),
)
