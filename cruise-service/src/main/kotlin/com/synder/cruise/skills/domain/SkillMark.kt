package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * What an organization's managers say of one of its skills: whether it is built around running tests ([needsTests]) — a
 * phase leaves it out while the project's sessions run none — and the phases they suggest it for.
 */
data class SkillMark(
    val needsTests: Boolean,
    val suggestedPhases: List<DeliveryPhase>,
) {
    companion object {
        /** What a skill nobody marked says: no tests, no phase suggested. */
        val NONE = SkillMark(needsTests = false, suggestedPhases = emptyList())
    }
}
