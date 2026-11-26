package com.synder.cruise.delivery.dto

import com.synder.cruise.sources.collector.service.PhaseSnapshot
import java.time.Instant

/**
 * The snapshot of the task's sources an agent reads, on a task whose phases read it: [url] is the agent's own read API for
 * it, relative to the portal — its index names the files — [snapshot] its number, [status] READY or PARTIAL, and
 * [staleSince] when Jira was seen to change after it was collected. Absent from the JSON on every other task.
 */
data class AgentSourcesRef(
    val url: String,
    val snapshot: Int,
    val status: String,
    val collectedAt: Instant?,
    val staleSince: Instant?,
) {
    companion object {
        fun of(
            url: String,
            snapshot: PhaseSnapshot,
        ) = AgentSourcesRef(url, snapshot.number, snapshot.status.name, snapshot.collectedAt, snapshot.staleSince)
    }
}
