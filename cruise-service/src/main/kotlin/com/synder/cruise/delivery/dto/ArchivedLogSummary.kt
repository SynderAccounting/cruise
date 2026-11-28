package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.LogArchiveReason
import java.time.Instant
import java.util.UUID

/** A log the task's log replaced: [phase]'s, gone for [reason] at [archivedAt], [length] characters long. */
data class ArchivedLogSummary(
    val id: UUID,
    val phase: DeliveryPhase,
    val epoch: Int,
    val reason: LogArchiveReason,
    val length: Int,
    val archivedAt: Instant,
)
