package com.synder.cruise.delivery.dto

/** One of a task's links to a tracker item. */
data class TaskLinkInfo(
    val id: String,
    /** JIRA or GITHUB. */
    val provider: String,
    /** The item as its tracker names it: `org/repo#123`, `ACME-1502`. */
    val externalId: String,
    val url: String?,
    /** The item the task was made from; the others are further items about the same work. */
    val primary: Boolean,
    /** OPEN, CLOSED or GONE, when last read. */
    val state: String,
)
