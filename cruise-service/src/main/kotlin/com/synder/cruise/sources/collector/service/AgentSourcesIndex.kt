package com.synder.cruise.sources.collector.service

import com.synder.cruise.sources.collector.domain.SnapshotStatus
import java.time.Instant

/** The index of a task's snapshot as an agent reads it — the shape the plan page gives the agents. */
data class AgentSourcesIndex(
    val task: String,
    val snapshot: Int,
    val status: SnapshotStatus,
    val collectedAt: Instant?,
    /** The issue's `updated` when it was read. */
    val jiraUpdatedAt: Instant?,
    /** When a phase start found Jira changed since; the snapshot itself stays as it was. */
    val staleSince: Instant?,
    val items: List<AgentSourceItem>,
    val notLoaded: List<AgentSourceItem>,
    val repos: List<AgentSourceRepo>,
    val requests: AgentRequestBudget,
)
