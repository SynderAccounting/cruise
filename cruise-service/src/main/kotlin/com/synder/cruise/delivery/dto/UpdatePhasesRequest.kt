package com.synder.cruise.delivery.dto

/** Body for PUT /{id}/phases — the phase names to keep enabled (canonical order is enforced server-side). */
data class UpdatePhasesRequest(
    val phases: List<String>,
)
