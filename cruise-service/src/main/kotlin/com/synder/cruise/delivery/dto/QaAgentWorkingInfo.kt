package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

/** A QA agent at work on a QA phase, as its heartbeat says: who, on which phase, last heard when, and its short note. */
data class QaAgentWorkingInfo(
    val agent: String,
    val phase: DeliveryPhase,
    val lastHeardAt: Instant,
    val note: String?,
)
