package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase

/** The [skills] — names — the project gives [phase] that an agent serving it did not report. */
data class MissingSkills(
    val phase: DeliveryPhase,
    val skills: List<String>,
)
