package com.synder.cruise.sources.collector.service

data class AgentSourceItem(
    val id: String,
    /** `jira-issue`, `jira-attachment`, `jira-linked-issue`, `figma`, `repository`. */
    val kind: String,
    val title: String?,
    val ref: String?,
    /** Its file, for `GET …/files?path=`; null when nothing was saved. */
    val path: String?,
    val revision: String?,
    val reason: String,
    val problem: String?,
    /** `collector`, or the run that asked for it — `RESEARCH #1`. */
    val by: String,
)
