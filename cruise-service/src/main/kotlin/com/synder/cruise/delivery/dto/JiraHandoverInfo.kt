package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.JiraHandoverState
import java.time.Instant

/** A QA hand-over under way, or the last one, failed: what the card says while the task waits on it. */
data class JiraHandoverInfo(
    /** RUNNING or FAILED — a hand-over that wrote its fields is not shown. */
    val state: JiraHandoverState,
    /** Why it failed. */
    val error: String?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    /** The task closes after this hand-over, with no QA phase: it hands over to the release, Migration config alone. */
    val qaSkipped: Boolean = false,
)
