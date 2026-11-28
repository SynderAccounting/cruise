package com.synder.cruise.sources.collector.service

/**
 * A repository of the task, at the commit the snapshot read: what `GET …/repos/{repo}/archive` answers when [archive] —
 * and otherwise, the portal keeping no clone of it (an organization whose sessions don't run here), what the
 * agent clones itself from [cloneUrl] and checks out at [commit].
 */
data class AgentSourceRepo(
    val repo: String,
    val base: String,
    val commit: String,
    /** Where the agent clones it from — the address its work order names; null while the GitHub organization is not set. */
    val cloneUrl: String?,
    /** Whether the archive endpoint serves it: false when the portal keeps no clone of it — the agent clones [cloneUrl]. */
    val archive: Boolean,
)
