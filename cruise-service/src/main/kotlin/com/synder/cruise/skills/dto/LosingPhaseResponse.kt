package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase

/** A phase of [project] (its name) that an update takes [skill] (its name) from: the update no longer finds the skill. */
data class LosingPhaseResponse(
    val project: String,
    val phase: DeliveryPhase,
    val skill: String,
)
