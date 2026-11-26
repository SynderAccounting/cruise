package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

data class FeedbackInfo(
    val phase: DeliveryPhase,
    val author: String?,
    val comment: String,
    val createdAt: Instant?,
    /** Repositories this change request applied to; null when it applied to all of them. */
    val repos: List<String>? = null,
)
