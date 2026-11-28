package com.synder.cruise.dashboard.dto

import java.time.Instant

/** A task that needs a person now. */
data class WaitingTask(
    val id: String,
    val issueKey: String,
    val summary: String?,
    val phase: String,
    val phaseStatus: String,
    /** Since when it waits: its phase finished or failed then; the task's own start where no phase timing says. */
    val since: Instant?,
    /** Why, when it is not the phase status: the task's GitHub issue was closed or deleted while it runs. */
    val reason: String? = null,
    /** Whether it is the viewer's: assigned to them, started by them or run under their name — as the Delivery list's "Mine". */
    val mine: Boolean = false,
)
