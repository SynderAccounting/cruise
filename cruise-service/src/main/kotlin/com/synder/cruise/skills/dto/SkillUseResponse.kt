package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.SkillMode

/** A phase of a project that uses a skill: [project] is the project's name, [mode] whether the phase offers or requires it. */
data class SkillUseResponse(
    val projectId: String,
    val project: String,
    val phase: DeliveryPhase,
    val mode: SkillMode,
)
