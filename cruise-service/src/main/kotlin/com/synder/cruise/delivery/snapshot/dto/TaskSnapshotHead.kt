package com.synder.cruise.delivery.snapshot.dto

import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import java.time.Instant

/**
 * One version of the task's snapshot: when, why, and by whom it was taken — null for a start nobody pressed; the keys it
 * changed from the version before ([changedKeys], none for version 1), and how many of the task's runs it was current for
 * ([sessions]).
 */
data class TaskSnapshotHead(
    val version: Int,
    val reason: SnapshotReason,
    val createdAt: Instant,
    val createdBy: String?,
    val changedKeys: List<String>,
    val sessions: Int,
)
