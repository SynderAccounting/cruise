package com.synder.cruise.delivery.dto

import java.time.Instant

/** One earlier change request on the task — context for a rework, not its assignment. */
data class PreviousRequest(
    val phase: String,
    val text: String,
    val author: String? = null,
    val requestedAt: Instant? = null,
)
