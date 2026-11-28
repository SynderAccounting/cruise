package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

data class PhaseTimingInfo(
    val phase: DeliveryPhase,
    val startedAt: Instant?,
    val completedAt: Instant?,
)
