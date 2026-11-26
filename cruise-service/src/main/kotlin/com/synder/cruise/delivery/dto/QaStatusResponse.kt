package com.synder.cruise.delivery.dto

import java.time.Instant

/** UI-shaped snapshot of the test servers' status, scoped to one task. */
data class QaStatusResponse(
    val configured: Boolean,
    val appUrl: String? = null,
    val availableNumbers: List<Int> = emptyList(),
    val queuedCount: Int = 0,
    val activelyTestingCount: Int = 0,
    val lastSyncedAt: Instant? = null,
    val taskCard: QaTaskCard? = null,
)
