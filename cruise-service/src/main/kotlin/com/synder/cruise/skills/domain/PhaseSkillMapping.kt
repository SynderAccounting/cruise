package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.util.UUID

/** One row of a project's mapping (`project_phase_skills`): [phase] offers or requires skill [skillId], as [mode] says. */
data class PhaseSkillMapping(
    val phase: DeliveryPhase,
    val skillId: UUID,
    val mode: SkillMode,
)
