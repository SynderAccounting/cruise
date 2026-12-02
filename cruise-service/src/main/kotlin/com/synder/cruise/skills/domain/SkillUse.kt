package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.util.UUID

/** Skill [skillId] in [phase] of project [projectName] ([projectId]), offered or required as [mode] says. */
data class SkillUse(
    val skillId: UUID,
    val projectId: UUID,
    val projectName: String,
    val phase: DeliveryPhase,
    val mode: SkillMode,
)
