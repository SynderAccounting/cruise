package com.synder.cruise.sources.collector.service

import com.synder.cruise.integration.Integration
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import java.nio.file.Path
import java.time.Instant

/**
 * The snapshot a phase reads: which one, where its folder is, when it was collected, and whether Jira changed since — and
 * [connectors], what besides Jira its sources may come from: the connectors the task's organization may use, which the
 * prompts name (every one unless told). [dataApiName] is the product the organization's data API names itself after, for
 * the same prompts; null while it names none.
 */
data class PhaseSnapshot(
    val number: Int,
    val status: SnapshotStatus,
    val dir: Path,
    val collectedAt: Instant?,
    val staleSince: Instant?,
    val connectors: Set<Integration> = Integration.SNAPSHOT_CONNECTORS,
    val dataApiName: String? = null,
)
