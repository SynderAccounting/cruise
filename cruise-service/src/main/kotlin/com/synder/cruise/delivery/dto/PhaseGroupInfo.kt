package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * One stage of the pipeline. The front end draws the phase strip and the stage filter from this rather
 * than keeping a second copy of the grouping — PhaseGroup is the only place it is written down.
 */
data class PhaseGroupInfo(
    val group: String,
    val label: String,
    val phases: List<DeliveryPhase>,
)
