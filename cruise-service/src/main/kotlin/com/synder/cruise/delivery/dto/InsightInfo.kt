package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

data class InsightInfo(
    val phase: DeliveryPhase,
    val source: String,
    val summary: String,
    val createdAt: Instant?,
)
