package com.synder.cruise.delivery.dto

data class TaskCreateFormResponse(
    /** The Jira project the issue goes into; null when the task is made in Cruise. */
    val projectKey: String?,
    val fields: List<TaskCreateFieldDto>,
    /** Where the task goes: CRUISE — made in Cruise, no Jira issue — or JIRA_AND_CRUISE — a Jira issue first. */
    val target: String = "JIRA_AND_CRUISE",
)
