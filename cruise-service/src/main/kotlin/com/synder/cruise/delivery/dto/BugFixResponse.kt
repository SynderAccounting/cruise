package com.synder.cruise.delivery.dto

import java.time.Instant

/** A QA bug's automated-fix state for the Bugs tab. */
data class BugFixResponse(
    val bugKey: String,
    val status: String,
    val logOutput: String?,
    val startedAt: Instant?,
    val mergedAt: Instant?,
    /** Last time the fix row changed (any save) — liveness signal for spotting a hung fix in the UI. */
    val updatedAt: Instant? = null,
    /** How many times QA sent the bug back after a merged fix (0 = first attempt). */
    val reworkCount: Int = 0,
    val prs: List<BugFixPrInfo>,
    val feedback: List<BugFixFeedbackInfo> = emptyList(),
    val fixReport: String? = null,
)
