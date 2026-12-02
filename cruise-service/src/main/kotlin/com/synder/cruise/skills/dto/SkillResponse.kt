package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.SkillStatus

/**
 * A skill of a collection on the organization's Skills page: the [name] a session invokes it by, its folder ([path], empty
 * for the collection's root), whether it runs scripts, its [status] with the reason when it is FAILED, the organization's
 * managers' marks — whether it needs tests, and the phases they suggest it for — and the [phases] of the organization's
 * projects that use it.
 */
data class SkillResponse(
    val id: String,
    val name: String,
    val description: String?,
    val path: String,
    val hasScripts: Boolean,
    val needsTests: Boolean,
    val status: SkillStatus,
    val error: String?,
    val suggestedPhases: List<DeliveryPhase>,
    val phases: List<SkillUseResponse>,
)
