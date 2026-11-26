package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.LogArchiveReason
import java.time.Instant
import java.util.UUID

/** One archived log, [log] its whole text. */
data class ArchivedLogResponse(
    val id: UUID,
    val phase: DeliveryPhase,
    val epoch: Int,
    val reason: LogArchiveReason,
    val length: Int,
    val archivedAt: Instant,
    val log: String,
)
