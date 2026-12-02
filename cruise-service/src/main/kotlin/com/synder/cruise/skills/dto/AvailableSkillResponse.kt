package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.SkillStatus

/**
 * A skill of the organization, with its [status] — only a READY one may be given to a phase — and its managers' marks:
 * whether it is built around running tests, and the phases they suggest it for.
 */
data class AvailableSkillResponse(
    val skillId: String,
    val name: String,
    val collection: String,
    val description: String?,
    val status: SkillStatus,
    val needsTests: Boolean,
    val suggestedPhases: List<DeliveryPhase>,
)
