package com.synder.cruise.delivery.dto

/**
 * Phase name → `local` (this server, whatever the global setting says), `external` (any registered agent) or
 * `external:<agent>`; omit a phase to follow the global setting.
 */
data class UpdatePhaseExecutorsRequest(
    val executors: Map<String, String> = emptyMap(),
)
