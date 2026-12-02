package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * A project's Phases & skills: the skills each of the five phases a session runs gets ([phases], every phase listed, in
 * order), the organization's skills to choose from ([available]), whether the project's sessions run tests — a skill that
 * needs them is left out while they do not — the engine each phase runs on now (skills reach Claude's sessions only),
 * whether it is the root project — whose sessions use the server's own Claude directory, and so get none of the
 * organization's skills — and whether the caller may change the mapping.
 */
data class ProjectSkillsResponse(
    val phases: Map<DeliveryPhase, List<PhaseSkillResponse>>,
    val available: List<AvailableSkillResponse>,
    val runTests: Boolean,
    val engines: Map<DeliveryPhase, String>,
    val rootProject: Boolean,
    val canEdit: Boolean,
)
